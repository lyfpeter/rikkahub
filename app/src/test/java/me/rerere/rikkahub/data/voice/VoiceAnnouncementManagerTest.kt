package me.rerere.rikkahub.data.voice

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.ArrayDeque

/**
 * TTS 播报队列语义测试（2026-12-15 修叠播配套）。
 *
 * Android MediaPlayer 不可 JVM 单测——这里测**队列语义**纯逻辑（轮次打断
 * 清空、空字节拒收），播放器路径由真机验证。通过反射读队列验证状态。
 */
class VoiceAnnouncementManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun manager() = VoiceAnnouncementManager(cacheDir = tmp.newFolder())

    @Test
    fun `enqueue empty audio is rejected`() {
        val m = manager()
        m.enqueue(ByteArray(0))
        assertTrue("空字节不应入队", queueOf(m).isEmpty())
    }

    @Test
    fun `interrupt clears pending queue`() {
        val m = manager()
        val announcement = VoiceAnnouncementManager::class.java.declaredClasses
            .first { it.simpleName == "Announcement" }
        val ctor = announcement.getDeclaredConstructor(File::class.java, Function0::class.java)
        ctor.isAccessible = true
        val queue = queueOf(m)
        queue.add(ctor.newInstance(File("a.mp3"), {}))
        queue.add(ctor.newInstance(File("b.mp3"), {}))
        assertTrue(queue.size == 2)

        m.interruptForNewTurn()
        assertTrue("轮次开始应清空待播队列", queue.isEmpty())
    }

    @Suppress("UNCHECKED_CAST")
    private fun queueOf(m: VoiceAnnouncementManager): ArrayDeque<Any> {
        val field = VoiceAnnouncementManager::class.java.getDeclaredField("queue")
        field.isAccessible = true
        return field.get(m) as ArrayDeque<Any>
    }
}
