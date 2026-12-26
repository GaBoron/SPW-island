// SPDX-License-Identifier: GPL-3.0-only
package io.github.gaboron.spwisland.host

import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Simulate a host notification during a read without touching a user's settings. */
internal fun checkConfigWatch() {
    checkHostSettings()
    val file = Path.of(System.getProperty("java.io.tmpdir"), "island-${UUID.randomUUID()}.json")
    val reads = LinkedBlockingQueue<Int>()
    val resume = CountDownLatch(1)
    val failure = AtomicReference<Throwable>()
    var count = 0
    val watcher = IslandConfigWatch(file, {
        reads.add(++count)
        if (count == 1) check(resume.await(5, TimeUnit.SECONDS))
        count != 2 // A partial second read must be retried even without another notification.
    }, failure::set)
    try {
        watcher.start()
        check(reads.poll(5, TimeUnit.SECONDS) == 1)
        repeat(32) { watcher.request() }
        resume.countDown()
        check(reads.poll(3, TimeUnit.SECONDS) == 2)
        check(reads.poll(3, TimeUnit.SECONDS) == 3)
        check(reads.poll(350, TimeUnit.MILLISECONDS) == null)
    } finally {
        resume.countDown()
        watcher.close()
    }
    watcher.close()
    watcher.request()
    check(reads.poll(150, TimeUnit.MILLISECONDS) == null)
    failure.get()?.let { throw it }
    println("Native settings notification coalescing, retry and close checks passed")
}
