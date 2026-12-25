/// Validates a request.
/// Returns the parsed version.
#[inline]
pub fn validate(req: &Request) -> Result<u32, Error> {
    // @step(validation): Check the header
    // Rejects unknown versions.
    let version = parse(req)?; // may fail early
    // @end
    if version == 0 {
        return Err(Error::Missing);
    }
    Ok(version)
}
