package sample.sync

class SyncViewModel(
    private val api: Api,
    private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {

    /** Loads the profile without blocking the UI. */
    suspend fun loadProfile(id: String): Profile = withContext(Dispatchers.IO) {
        val response = api.fetch(id)
        response.body ?: error("Empty body for $id")
    }

    fun refresh() {
        // Refresh in the background.
        viewModelScope.launch(Dispatchers.Default + errorHandler) {
            val user = async { api.user() }
            val orders = async(ioDispatcher) {
                delay(100)
                api.orders()
            }
            render(user.await(), orders.await())
        }

        GlobalScope.launch {
            withContext(ioDispatcher) {
                api.log("refresh")
            }
        }

        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch(start = CoroutineStart.LAZY) {
            showSpinner()
        }
    }

    suspend fun loadAll(ids: List<String>) = coroutineScope {
        ids
            .map { id ->
                async(Dispatchers.IO.limitedParallelism(4)) { api.fetch(id) }
            }
            .awaitAll()
    }

    fun ticks(): Flow<Int> = flow {
        var tick = 0
        while (true) {
            emit(tick++)
            delay(1_000)
        }
    }

    fun events(): Flow<Event> {
        return callbackFlow {
            val listener = api.listen { event -> trySend(event) }
            send(Event.Connected)
            awaitClose { listener.cancel() }
        }
    }

    suspend fun publish(event: Event) {
        bus.emit(event)
        withTimeoutOrNull(5_000) {
            api.push(event)
        } ?: throw TimeoutException("push")
    }
}

val fibonacci = sequence {
    var pair = 0 to 1
    while (true) {
        yield(pair.first)
        pair = pair.second to pair.first + pair.second
    }
}

fun main() = runBlocking {
    awaitAll(launchServer(), launchClient())
    yield()
}
