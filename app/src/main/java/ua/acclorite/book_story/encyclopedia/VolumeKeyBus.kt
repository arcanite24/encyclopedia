package ua.acclorite.book_story.encyclopedia

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.atomic.AtomicInteger

object VolumeKeyBus {
    enum class Direction {
        PREVIOUS,
        NEXT
    }

    private val activeConsumers = AtomicInteger(0)
    private val _events = MutableSharedFlow<Direction>(extraBufferCapacity = 16)
    val events = _events.asSharedFlow()

    fun registerConsumer() {
        activeConsumers.incrementAndGet()
    }

    fun unregisterConsumer() {
        activeConsumers.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
    }

    fun isActive(): Boolean = activeConsumers.get() > 0

    fun emit(direction: Direction) {
        _events.tryEmit(direction)
    }
}
