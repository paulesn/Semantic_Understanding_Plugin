package sample.server

fun Application.configureRouting(repository: UserRepository) {
    routing {
        route("/api/v1/organisations/{organisation}/members") {
            // Returns one user.
            get("/users/{id}") {
                val id = call.parameters["id"] ?: return@get call.respond(HttpStatusCode.BadRequest)
                val user = repository.find(id)
                    ?: throw NotFoundException("user $id")
                call.respond(user)
            }

            authenticate("admin", optional = false) {
                post {
                    call.receive<User>().let { user ->
                        repository.save(user)
                        call.respond(HttpStatusCode.Created)
                    }
                }
            }
        }
    }
}

class UserRoutesTest : FunSpec({
    test("returns 404 when the user does not exist") {
        withClient<HttpClient> { client ->
            client.get("/users/42").status shouldBe NotFound
        }
    }

    "a string can name a block" {
        println("https://example.com") // trailing
    }
})
