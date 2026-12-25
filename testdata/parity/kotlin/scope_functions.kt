package sample.scopes

fun greet(user: User?, session: Session, binding: Binding) {
    user?.let {
        println("Hello ${it.name}")
        session.touch()
    }

    // Fill the view from the session.
    with(binding) {
        title.text = session.title
        subtitle.text = session.subtitle
    }

    val request = Request().apply {
        url = "https://example.com" // not a comment: the URL
        method = "GET"
    }

    session.lastRequest = request.also { sent ->
        println(sent)
        println("logged")
    }

    val report = buildString {
        appendLine("Report")
        append(session.title)
    }

    run {
        println(report)
        println("done")
    }

    repeat(3) {
        session.touch()
        println(it)
    }
}

fun importFile(path: String, lock: Lock): Int {
    val count = File(path).bufferedReader().use { reader ->
        val header = reader.readLine() ?: return 0
        header.length
    }

    lock.withLock {
        counter += count
        println("imported")
    }

    synchronized(registry) {
        registry.add(path)
        println("registered")
    }

    // Broken files are skipped.
    runCatching {
        parse(path)
    }.onFailure { problem ->
        // Reported, but never fatal.
        // The next file may be fine.
        println(problem)
    }

    return findImporter(path)?.let { importer ->
        importer.run(path)
        importer.count
    } ?: run {
        println("No importer")
        -1
    }
}

fun describe(items: List<Item>, repository: Repository) {
    repository.findAllMatching(items, includeArchived = false, limit = 100)?.also {
        println(it)
        println("found")
    }
    session.connection!!.transaction(readOnly = true) {
        println("reading")
    }
}
