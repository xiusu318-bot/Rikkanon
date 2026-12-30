package me.rerere.workspace

/**
 * 串行化子进程创建：terminal 的 JNI forkpty 和 ProcessBuilder.start() 不能并发。
 * 并发时 native fork 出来的子进程会把 ProcessBuilder 刚建好的内部管道 fd 一起复制走并一直留着，
 * 导致 start() 等管道 EOF 永远等不到。
 */
object ProcessStartLock {
    @JvmField
    val lock = Any()
}
