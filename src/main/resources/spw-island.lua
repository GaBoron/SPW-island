-- SPDX-License-Identifier: GPL-3.0-only
-- Windows x64. Only cropped premultiplied BGRA and an optional silhouette cross the process boundary.
local obs = obslua
local bit = require("bit")
local ffi = require("ffi")
local gs = ffi.load("obs")
ffi.cdef[[
void *OpenFileMappingA(unsigned long, int, const char *);
void *MapViewOfFile(void *, unsigned long, unsigned long, unsigned long, size_t);
int UnmapViewOfFile(const void *);
int CloseHandle(void *);
unsigned long GetTickCount(void);
void *gs_texture_create(uint32_t, uint32_t, int, uint32_t, const uint8_t **, uint32_t);
void gs_texture_destroy(void *);
void gs_texture_set_image(void *, const uint8_t *, uint32_t, bool);
void obs_source_draw(void *, int, int, uint32_t, uint32_t, bool);
]]

local shader = [[
uniform float4x4 ViewProj;
uniform texture2d image;
uniform texture2d island;
uniform float2 origin;
uniform float2 extent;
uniform float2 pixel;
uniform float mode;
uniform float zoom;

sampler_state linearSampler {
    Filter = Linear;
    AddressU = Clamp;
    AddressV = Clamp;
};

struct Vertex {
    float4 pos : POSITION;
    float2 uv : TEXCOORD0;
};

Vertex VS(Vertex v) {
    v.pos = mul(float4(v.pos.xyz, 1.0), ViewProj);
    return v;
}

float2 field(float2 p) {
    if (min(p.x,p.y) < 0.0 || max(p.x,p.y) > 1.0) return 0.0;
    return island.Sample(linearSampler, float2(p.x, 0.5 + p.y * 0.5)).rg;
}

float2 slope(float2 p, float2 d) {
    float2 x = float2(d.x, 0.0);
    float2 y = float2(0.0, d.y);
    return float2(field(p+x).g-field(p-x).g, field(p+y).g-field(p-y).g);
}

float4 blur(float2 uv, float2 d) {
    float2 x = float2(d.x,0.0);
    float2 y = float2(0.0,d.y);
    float4 sum = image.Sample(linearSampler,uv) * 4.0;
    sum += (image.Sample(linearSampler,uv+x) + image.Sample(linearSampler,uv-x)
          + image.Sample(linearSampler,uv+y) + image.Sample(linearSampler,uv-y)) * 2.0;
    sum += image.Sample(linearSampler,uv+x+y) + image.Sample(linearSampler,uv-x-y)
         + image.Sample(linearSampler,uv+x-y) + image.Sample(linearSampler,uv-x+y);
    return sum * 0.0625;
}

float4 PS(Vertex v) : TARGET {
    float4 bg = image.Sample(linearSampler,v.uv);
    float2 p = (v.uv-origin)/extent;
    if (min(p.x,p.y) < 0.0 || max(p.x,p.y) > 1.0) return bg;
    float4 fg = island.Sample(linearSampler,float2(p.x, p.y * (mode > 0.5 ? 0.5 : 1.0)));
    if (mode > 0.5) {
        float mask = field(p).r;
        if (mask > 0.0) {
            float2 stepUV = pixel * zoom;
            float4 soft = blur(v.uv, stepUV * 2.25);
            if (mode > 1.5) {
                float2 delta = stepUV / extent;
                float2 n = slope(p,delta*3.0);
                n *= min(2.2,1.0/max(length(n),0.001));
                float rim = saturate(length(n));
                float2 bent = v.uv + n * stepUV * (rim * 16.0);
                float4 glass = image.Sample(linearSampler,bent);
                glass.r = image.Sample(linearSampler,bent + n * stepUV).r;
                glass.b = image.Sample(linearSampler,bent - n * stepUV).b;
                glass.rgb += glass.a * (0.12 + 0.26 * abs(dot(n,float2(0.6,0.8))));
                soft = lerp(soft,glass,saturate(rim*2.0));
            } else {
                soft = lerp(soft,blur(v.uv,stepUV*5.0),0.45);
            }
            bg = lerp(bg,soft,mask);
        }
    }
    return fg + bg * (1.0-fg.a);
}

technique Draw {
    pass {
        vertex_shader = VS(v);
        pixel_shader = PS(v);
    }
}
]]

local capacity = 64 + 3600 * 1024 * 8
local win = ffi.C
local function unmap(d)
    if d.header ~= nil then win.UnmapViewOfFile(ffi.cast("void *",d.header)) end
    d.header, d.sequence, d.ready, d.buffer = nil, nil, false, nil
end

local function release_frame(d)
    if d.texture ~= nil then gs.gs_texture_destroy(d.texture) end
    if d.target then obs.gs_texrender_destroy(d.target) end
    d.texture, d.target = nil, nil
end

-- Source callbacks hold the Lua lock. Only the render thread may take the
-- graphics lock first, so hand off GPU objects even for the last source.
local pending = {}
local function release_pending()
    for i = #pending, 1, -1 do
        local d = pending[i]
        release_frame(d)
        if d.effect then obs.gs_effect_destroy(d.effect) end
        pending[i] = nil
    end
end

function script_unload()
    -- OBS detaches render callbacks and destroys Lua sources before unload.
    if #pending == 0 then return end
    obs.obs_enter_graphics()
    local ok, err = pcall(release_pending)
    obs.obs_leave_graphics()
    if not ok then error(err) end
end

local function connect(d, now)
    if d.retry and (now-d.retry)%4294967296 < 500 then return false end
    d.retry = now
    local handle = win.OpenFileMappingA(6, 0, "Local\\SPWIslandCanvas1")
    if handle == nil then return false end
    local ptr = win.MapViewOfFile(handle, 6, 0, 0, capacity)
    win.CloseHandle(handle)
    if ptr == nil then return false end
    d.header = ffi.cast("volatile uint32_t *",ptr)
    return true
end

-- Lua bindings cannot pass byte arrays to gs_texture_set_image. Draw through the
-- default effect into a texrender so the filter can bind an ordinary OBS texture.
local function upload(d, w, h)
    if d.texture == nil or d.tw ~= w or d.th ~= h then
        if d.texture ~= nil then gs.gs_texture_destroy(d.texture) end
        d.texture = gs.gs_texture_create(w,h,obs.GS_BGRA,1,nil,obs.GS_DYNAMIC)
        d.tw, d.th = w, h
        if d.texture == nil then return false end
    end
    gs.gs_texture_set_image(d.texture,d.buffer,w*4,false)
    if not d.filter then return true end
    d.target = d.target or obs.gs_texrender_create(obs.GS_RGBA,obs.GS_ZS_NONE)
    if d.target == nil then return false end
    obs.gs_texrender_reset(d.target)
    if not obs.gs_texrender_begin(d.target,w,h) then return false end
    obs.gs_ortho(0,w,0,h,-100,100)
    obs.gs_blend_state_push()
    obs.gs_enable_blending(false)
    local effect = obs.obs_get_base_effect(obs.OBS_EFFECT_DEFAULT)
    while obs.gs_effect_loop(effect,"Draw") do
        gs.obs_source_draw(d.texture,0,0,w,h,false)
    end
    obs.gs_blend_state_pop()
    obs.gs_texrender_end(d.target)
    return true
end

local function receive(d)
    local now = tonumber(win.GetTickCount())
    if d.header == nil and not connect(d,now) then return false end
    local a = d.header
    a[0] = now
    local seq, stamp = a[1], a[2]
    if stamp == 0 or (now-stamp)%4294967296 > 2000 then
        unmap(d)
        release_frame(d)
        return false
    end
    if seq == d.sequence or seq%2 == 1 then return d.ready end
    local w,h,mode,x,y,cw,ch,scale = a[3],a[4],a[5],a[6],a[7],a[8],a[9],a[10]
    if w < 1 or h < 1 or w > 3600 or h > 1024 or mode > 2 or x > 100 or y > 100
        or cw < 320 or cw > 7680 or ch < 180 or ch > 4320 or scale < 25 or scale > 300 then
        return seq ~= a[1] and d.ready or false
    end
    local rows = d.filter and mode > 0 and h*2 or h
    local count = w*rows*4
    if not d.buffer or ffi.sizeof(d.buffer) < count then d.buffer = ffi.new("uint8_t[?]",count) end
    ffi.copy(d.buffer,ffi.cast("const void *",a+16),count)
    if seq ~= a[1] then return d.ready end
    d.ready = upload(d,w,rows)
    if not d.ready then return false end
    d.sequence, d.w, d.h, d.mode = seq,w,h,mode
    d.x, d.y, d.cw, d.ch, d.zoom = x/100,y/100,cw,ch,scale/100
    return true
end

local function place(d,w,h)
    local ratio = math.min(1,w/d.w,h/d.h)
    local width = math.max(1,math.floor(d.w*ratio+0.5))
    local height = math.max(1,math.floor(d.h*ratio+0.5))
    return math.floor((w-width)*d.x+0.5),math.floor((h-height)*d.y+0.5),width,height
end

local function render_source(d)
    if not receive(d) then return end
    local x,y,w,h = place(d,d.cw,d.ch)
    obs.gs_blend_state_push()
    obs.gs_blend_function(obs.GS_BLEND_ONE,obs.GS_BLEND_INVSRCALPHA)
    local effect = obs.obs_get_base_effect(obs.OBS_EFFECT_DEFAULT)
    while obs.gs_effect_loop(effect,"Draw") do
        gs.obs_source_draw(d.texture,x,y,w,h,false)
    end
    obs.gs_blend_state_pop()
end

local pair_vec
local function pair(param,x,y)
    pair_vec = pair_vec or obs.vec2()
    obs.vec2_set(pair_vec,x,y)
    obs.gs_effect_set_vec2(param,pair_vec)
end

local function ensure_effect(d)
    if d.params then return d.effect end
    -- Cache compilation failure as well, to avoid retrying on every frame.
    d.params = {}
    d.effect = obs.gs_effect_create(shader,"spw-island.effect",nil)
    if d.effect then
        for _,name in ipairs({"origin","extent","pixel","mode","zoom","island"}) do
            d.params[name] = obs.gs_effect_get_param_by_name(d.effect,name)
        end
    end
    return d.effect
end

local function render_filter(d)
    local target = obs.obs_filter_get_target(d.source)
    local w = target and obs.obs_source_get_base_width(target) or 0
    local h = target and obs.obs_source_get_base_height(target) or 0
    if w == 0 or h == 0 or not ensure_effect(d) or not receive(d) then
        obs.obs_source_skip_video_filter(d.source)
        return
    end
    if not obs.obs_source_process_filter_begin(d.source,obs.GS_RGBA,obs.OBS_NO_DIRECT_RENDERING) then return end
    local x,y,width,height = place(d,w,h)
    local p = d.params
    pair(p.origin,x/w,y/h)
    pair(p.extent,width/w,height/h)
    pair(p.pixel,1/w,1/h)
    obs.gs_effect_set_float(p.mode,d.mode)
    obs.gs_effect_set_float(p.zoom,d.zoom*width/d.w)
    obs.gs_effect_set_texture(p.island,obs.gs_texrender_get_texture(d.target))
    obs.gs_blend_state_push()
    obs.gs_blend_function(obs.GS_BLEND_ONE,obs.GS_BLEND_INVSRCALPHA)
    obs.obs_source_process_filter_end(d.source,d.effect,w,h)
    obs.gs_blend_state_pop()
end

local function register(filter)
    local def = {
        id = filter and "spw_island_filter" or "spw_island_canvas",
        type = filter and obs.OBS_SOURCE_TYPE_FILTER or obs.OBS_SOURCE_TYPE_INPUT,
        output_flags = bit.bor(obs.OBS_SOURCE_VIDEO, obs.OBS_SOURCE_CUSTOM_DRAW),
        get_name = function() return filter and "灵动词岛 · 场景背景" or "灵动词岛 · 透明画布" end,
        video_render = filter and render_filter or render_source
    }
    if filter then
        def.get_width = function(d)
            local target = obs.obs_filter_get_target(d.source)
            return target and obs.obs_source_get_base_width(target) or 0
        end
        def.get_height = function(d)
            local target = obs.obs_filter_get_target(d.source)
            return target and obs.obs_source_get_base_height(target) or 0
        end
    else
        def.get_width = function(d) return d.cw end
        def.get_height = function(d) return d.ch end
    end
    def.create = function(settings,source)
        return {source=source, filter=filter, cw=1920, ch=1080}
    end
    def.destroy = function(d)
        unmap(d)
        if d.texture ~= nil or d.target or d.effect then
            pending[#pending+1] = {texture=d.texture, target=d.target, effect=d.effect}
            d.texture, d.target, d.effect, d.params = nil, nil, nil, nil
        end
    end
    obs.obs_register_source(def)
end

function script_description()
    return "在 SPW 中启用 OBS 输出。右键场景添加“灵动词岛 · 场景背景”效果滤镜以使用实时玻璃，或单独添加“灵动词岛 · 透明画布”来源。两者选一。"
end

obs.obs_add_main_render_callback(release_pending)
register(true)
register(false)
