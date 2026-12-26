-- SPDX-License-Identifier: GPL-3.0-only
-- Run from the project root with luajit test/ObsLifecycle.lua
local defs, render, phase = {}, nil, "load"
local live, compiled, skipped = {}, 0, 0
local function allocate()
    assert(phase == "render")
    local object = {}
    live[object] = true
    return object
end
local function destroy(object)
    assert(phase == "render" or phase == "unload-graphics")
    assert(live[object], "duplicate release")
    live[object] = nil
end

package.loaded.ffi = {
    cdef = function() end,
    load = function() return {gs_texture_destroy = destroy} end,
    C = {
        GetTickCount = function() return 1 end,
        OpenFileMappingA = function() return nil end
    }
}
obslua = {
    OBS_SOURCE_VIDEO = 1, OBS_SOURCE_CUSTOM_DRAW = 2,
    obs_register_source = function(def) defs[def.id] = def end,
    obs_add_main_render_callback = function(fn) render = fn end,
    obs_enter_graphics = function()
        assert(phase == "unload", "graphics lock requested during " .. phase)
        phase = "unload-graphics"
    end,
    obs_leave_graphics = function()
        assert(phase == "unload-graphics")
        phase = "unload"
    end,
    obs_filter_get_target = function(source) return source end,
    obs_source_get_base_width = function() return 1920 end,
    obs_source_get_base_height = function() return 1080 end,
    obs_source_skip_video_filter = function() skipped = skipped + 1 end,
    gs_effect_create = function()
        compiled = compiled + 1
        if compiled == 1 then return allocate() end
    end,
    gs_effect_get_param_by_name = function() return {} end,
    gs_effect_destroy = destroy,
    gs_texrender_destroy = destroy
}
dofile("src/main/resources/spw-island.lua")
local filter, canvas = defs.spw_island_filter, defs.spw_island_canvas
phase = "create"
local a, b = filter.create(nil, {}), canvas.create(nil, {})
phase = "render"
filter.video_render(a)
filter.video_render(a)
assert(compiled == 1 and skipped == 2)
-- Simulate a previously uploaded frame on both paths.
a.texture, a.target, b.texture = allocate(), allocate(), allocate()
phase = "destroy"
filter.destroy(a)
canvas.destroy(b)
assert(next(live))
phase = "render"
render()
render()
assert(not next(live))

phase = "create"
local failed, last = filter.create(nil, {}), canvas.create(nil, {})
phase = "render"
filter.video_render(failed)
filter.video_render(failed)
assert(compiled == 2 and skipped == 4)
last.texture = allocate()
phase = "destroy"
filter.destroy(failed)
canvas.destroy(last)
phase = "unload"
script_unload()
assert(phase == "unload" and not next(live))
print("OBS Lua source lifecycle checks passed")
