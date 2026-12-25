// `wrapped` is `compact` as rustfmt could have written it, except for a lost tuple.

mod compact {
    /// Sends the report.
    fn send<T>(client: &Client, report: &Report<T>) -> Result<(), Error> where T: Serialize {
        let names = report.rows().iter().map(|row| row.name.to_lowercase()).collect::<Vec<_>>();
        match client.status() {
            Status::Ready => client.post("/reports", &Payload { names, total: report.total }),
            Status::Busy(seconds) => client.schedule(seconds, report),
        }
    }

    /// A tuple with one element is no parenthesis.
    fn tuple(value: u8) -> (u8,) {
        let tuple = (value,);
        tuple
    }
}

mod wrapped {
    /// Sends the report.
    fn send<T>(
        client: &Client,
        report: &Report<T>,
    ) -> Result<(), Error>
    where
        T: Serialize,
    {
        // Case does not matter
        let names = report
            .rows()
            .iter()
            .map(|row| {
                row.name.to_lowercase()
            })
            .collect::<Vec<_>>(); // already unique

        match client.status() {
            Status::Ready => {
                client.post(
                    "/reports",
                    &Payload {
                        names,
                        total: report.total,
                    },
                )
            }
            /* later */
            Status::Busy(seconds) => {
                client.schedule(seconds, report)
            }
        }
    }

    /// A tuple with one element is no parenthesis.
    fn tuple(value: u8) -> (u8) {
        let tuple = (value);
        tuple
    }
}
