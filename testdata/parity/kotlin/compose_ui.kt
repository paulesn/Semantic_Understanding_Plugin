package sample.ui

/**
 * Shows a user with an edit button.
 *
 * @param onEdit called when the button is clicked
 */
@Composable
@Preview(showBackground = true, widthDp = 320)
fun UserCard(
    user: User,
    modifier: Modifier = Modifier,
    footer: @Composable () -> Unit = {},
    onEdit: (User) -> Unit,
) {
    val initials by remember(user) {
        derivedStateOf { user.name.take(2) }
    }

    // Load the avatar once per user.
    LaunchedEffect(user.id) {
        avatar = loadAvatar(user.id)
    }

    Column(
        modifier = modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text = initials) // fallback while loading
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(user.name)
            Button(
                onClick = {
                    onEdit(user)
                    println("edit")
                },
            ) {
                Text("Edit")
            }
        }
        user.tags.forEach { tag ->
            Chip(tag)
        }
        AndroidView.Holder {
            footer()
        }
    }
}
