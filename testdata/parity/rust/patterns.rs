enum Width {
    Byte,
    Short,
    Int,
    Long,
}

fn describe(width: Width, size: u8) -> String {
    let name = match width {
        small @ (Width::Byte | Width::Short) => {
            format!("small {}", small.name())
        }
        ref large @ (Width::Int | Width::Long) => {
            format!("large {}", large.name())
        }
    };
    match size {
        n @ 1..=4 if n != 3 => {
            log(n);
            name
        }
        #[cfg(test)]
        n @ (5 | 6) => {
            log(n);
            name
        }
        // Anything else is an error
        n @ (7 | 8) => {
            log(n);
            String::new()
        }
        _ => unreachable!("no size {size}"),
    }
}

fn connect(config: Config) -> Result<Stream, Error> {
    let Config {
        #[cfg(unix)]
        path,
        #[cfg(not(unix))]
            path: _,
        ref host,
        ..
    } = config;
    match resolve(host)? {
        Address {
            #[cfg(feature = "ipv6")]
            scope,
            port,
            ..
        } if port > 0 => {
            open(host, port)
        }
        #[cfg(unix)]
        Address { port, .. } => {
            open(path, port)
        }
    }
}
