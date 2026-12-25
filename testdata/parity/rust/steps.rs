// region Handshake
/// Negotiates the protocol version.
fn handshake(stream: &mut Stream) -> Result<Session, Error> {
    // @step(io): Read the client hello
    // Blocks until the first record arrives.
    let hello = stream.read_record()?; // at most 16 KiB
    let docs = "https://example.com//hello"; // see section 4
    // @end

    // @step(validation): Reject old clients
    // Versions before 3 lack key pinning.
    if hello.version < 3 {
        // @step(error): Tell the client why
        stream.send(Alert::VERSION)?;
        // @end
        return Err(Error::Version(hello.version));
    }
    // @end

    // @step: Derive keys
    let secret = match hello.share {
        Some(share) => derive(share), // X25519
        None => return Err(Error::NoShare),
    };
    // @end
    // Everything below runs encrypted
    let session = Session::open(secret, |record| {
        let quote = '"'; // not a string
        record.seal(quote)
    });
    Ok(session)
}
// endregion
fn after_the_region<'a>(input: &'a str) -> &'a str {
    let raw = r#"// not a "comment""#; // raw string
    /* inline */ input.trim_matches(raw) // trailing
}

// @step(transform): Compatibility layer
fn legacy_handshake() {
    handshake(&mut Stream::default()).ok();
}
// @end
