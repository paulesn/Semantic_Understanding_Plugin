package sample.stats

class OrderStatistics(private val orders: List<Order>) {

    fun topCustomers(limit: Int): List<String> {
        // Rank customers by revenue.
        // Cancelled orders do not count.
        val ranked = orders
            .filterNot { it.cancelled }
            .groupBy { it.customer }
            .mapValues { (_, customerOrders) ->
                customerOrders.sumOf { it.total }
            }
            .toList()
            .sortedByDescending { it.second }

        return ranked.take(limit).map { it.first }
    }

    fun print() {
        orders.forEach { order ->
            println(order.id)
            println(order.total)
        }

        orders.filter { it.total > 100 }.forEach {
            println(it)
        }

        val ids = orders.map { it.id }.joinToString(
            separator = ",",
        )

        orders.forEachIndexed outer@{ index, order ->
            if (order.cancelled) return@outer
            println("$index: $ids")
        }
    }

    fun open(client: Client) = client.newBuilder()
        .url("/orders")
        .retry(2)
        .build()

    fun watch(updates: Flow<Order>, scope: CoroutineScope) {
        updates
            .onEach { println(it) }
            .catch { cause ->
                println(cause)
            }
            .launchIn(scope)

        updates.collect {
            println(it)
        }
    }
}
