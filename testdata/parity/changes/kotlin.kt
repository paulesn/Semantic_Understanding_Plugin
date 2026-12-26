package shop

import java.io.File
import java.time.Instant

/** Keeps orders. */
class Store(private val file: File) {
    private val orders = mutableListOf<Order>()

    @Transactional
    fun add(order: Order) {
        require(order.isValid)
        orders += order
        save()
    }

    /** Writes all orders. */
    fun save() {
        file.bufferedWriter().use { writer ->
            // Oldest first
            for (order in orders.sortedBy { it.time }) {
                writer.write(order.id)
                writer.newLine()
            }
            writer.flush()
        }
    }

    fun find(id: String): Order? = orders.firstOrNull { it.id == id }

    fun describe(state: State): String = when (state) {
        State.OPEN -> "open"
        State.CLOSED -> {
            count("closed")
            log("closed")
            notify("closed")
            archive("closed")
            "closed"
        }
        State.LOST -> "lost"
    }

    companion object {
        const val QUERY = """
            select *
            from orders
        """
    }
}

val levels = listOf(
    Level(
        "low",
    ),
    Level(
        "high",
    ),
    Level(
        "max",
    ),
)

fun main() {
    // @step: Open the store
    val store = Store(File("orders"))
    store.add(Order(Instant.now()))
    // @end
    println(store.find("1"))
}
