package sample.settings

/** Reads user settings lazily. */
class SettingsStore(private val source: Source, private val clock: Clock) {

    /**
     * Parsed settings, loaded on first access.
     * Later changes on disk are ignored.
     */
    private val settings: Map<String, String> by lazy {
        source.readLines()
            .filter { "=" in it }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    val cache by lazy(LazyThreadSafetyMode.NONE) { HashMap<String, Any>() }

    /** Name shown in the title bar. */
    @get:JvmName("title")
    val displayName: String
        get() {
            val name = settings["name"]
            return name ?: "Untitled"
        }

    var theme: Theme = Theme.LIGHT
        set(value) {
            field = value
            notifyListeners()
        }

    var fontSize: Int
        // Clamped to a readable size.
        get() {
            val raw = settings["font"]?.toIntOrNull()
            return raw?.coerceIn(8, 40) ?: 12
        }
        set(value) {
            cache["font"] = value
            notifyListeners()
        }

    val isStale: Boolean
        get() = when {
            settings.isEmpty() -> true
            else -> clock.now() > source.lastModified
        }

    // Invoked after every change.
    var onChange: (String) -> Unit = { key ->
        println("changed $key")
        notifyListeners()
    }

    private val watcher = object : FileWatcher(source.path), AutoCloseable {
        override fun onModified() {
            cache.clear()
        }

        override fun close() = stop()
    }

    private fun notifyListeners() {
        val byLength = fun(a: String, b: String): Int {
            return a.length - b.length
        }
        source.schedule({
            settings.keys.sortedWith(byLength)
        }, 100)
        watcher.onError = { error ->
            println(error)
        }
    }
}
