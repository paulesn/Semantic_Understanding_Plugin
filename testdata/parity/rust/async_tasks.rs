/// Serves requests until shutdown.
#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let listener = TcpListener::bind("0.0.0.0:80").await?;

    // Reload the configuration in the background
    let reloader = tokio::spawn(async move {
        config::watch().await
    });

    tokio::spawn(async move {
        signals::forward().await;
    });

    let stats = async {
        metrics::collect().await;
    };

    let handler = |request: Request| async move {
        let body = request.body().await?;
        route(body).await
    };

    let retry = async move |attempt: u32| {
        sleep(BACKOFF * attempt).await;
    };

    loop {
        // Macro input is opaque: nothing inside `select!` is a block or an exit
        tokio::select! {
            accepted = listener.accept() => {
                handler(accepted?).await?;
            }
            _ = shutdown() => break,
        }
    }

    reloader
        .await?
        .into_iter()
        .map(|change| change.path)
        .for_each(drop);
    Ok(())
}
