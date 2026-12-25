fn classify(frame: &Frame, limits: &Limits) -> Verdict {
    // Oversized frames never reach the parser
    // The limit is negotiated per connection.
    if frame.len() > limits.max {
        return Verdict::Reject;
    } else if frame.is_empty() {
        return Verdict::Ignore;
    } else {
        if frame.is_control()
            && !limits.allow_control
        {
            return Verdict::Reject;
        }
    }

    if let Some(origin) = frame.origin() && !origin.is_trusted_by_configuration() {
        log_untrusted(origin);
    }
    if frame.is_urgent() { limits.relax(); }

    let Some(header) = frame.header() else {
        return Verdict::Ignore;
    };

    // Both parts are required
    let (Ok(kind), Ok(size)) = (header.kind(), header.size()) else {
        return Verdict::Reject;
    };

    let (Some(first), Some(last)): (Option<u8>, Option<u8>) = frame.bounds() else {
        return Verdict::Reject;
    };

    let Some(tail) = frame
        .tail()
    else { return Verdict::Accept };

    let verdict = match kind {
        Kind::Data if size > 0 => {
            Verdict::Accept
        }
        // Keep-alive frames carry no payload
        Kind::Ping
        | Kind::Pong => Verdict::Ignore,
        Kind::Reset
        | Kind::Close => Verdict::Reject,
        #[cfg(feature = "legacy")]
        Kind::Legacy { version, .. } if version < limits.oldest_supported_version => {
            Verdict::Reject
        }
        #[cfg(feature = "tracing")]
        Kind::Trace => Verdict::Ignore,
        Kind::Batch(frames) => match frames.len() {
            0 => Verdict::Ignore,
            _ => Verdict::Accept,
        },
        _ => unreachable!("filtered above"),
    };

    // SAFETY: `tail` is at least four bytes long.
    // Checked by `Frame::tail`.
    #[allow(clippy::cast_ptr_alignment)]
    unsafe {
        checksum(tail.as_ptr().cast::<u32>());
    }
    let parity = unsafe {
        parity_unchecked(first, last)
    };
    unsafe { release(parity) };

    verdict
}
