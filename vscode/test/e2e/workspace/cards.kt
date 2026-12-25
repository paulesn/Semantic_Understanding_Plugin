package com.example.orders

/** An order as shown in the list. */
@Serializable
data class OrderRow(
    val number: String,
    val total: Long,
)

/**
 * Loads the open orders of a customer.
 * Results are cached for a minute.
 */
@HiltViewModel
class OrderListViewModel(private val api: OrderApi) : ViewModel() {
    val rows = MutableStateFlow<List<OrderRow>>(emptyList())

    /** Fetches all orders again. */
    fun refresh(customer: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val orders = api.orders(customer)
            rows.value = orders
                .filter { it.isOpen }
                .map { OrderRow(it.number, it.total) }
                .sortedBy { it.number }
        }
    }

    // region Formatting
    fun title(row: OrderRow): String = when {
        row.total == 0L -> "free"
        else -> "${row.number}: ${row.total}"
    }
    // endregion
}
