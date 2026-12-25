fn summarize(orders: &[Order], index: &Index) -> Result<Report, Error> {
    // Paid orders, newest first
    let names: Vec<_> = orders
        .iter()
        .filter(|order| order.paid)
        .map(|order| {
            let customer = index.customer(order.id);
            customer.name.to_uppercase()
        })
        .collect::<Vec<String>>();

    // Add up all lines
    orders.iter().for_each(|order| {
        index.add(order.total);
        index.touch(order.id);
    });

    let total = load_lines(index.path(), Mode::Read)?
        .lines
        .into_iter()
        .map(parse_line)
        .collect::<Result<Vec<_>, _>>()?
        .len();

    // Describes the loop, not the closure in its head
    for bucket in orders.chunk_by(|a, b| {
        // Orders of one day form a bucket
        a.day == b.day
    }) {
        index.flush(bucket);
    }

    // A builder, not a pipeline
    let request = Request::builder()
        .method("POST")
        .uri(index.uri())
        .body(names.join(","))?;

    let short = orders.iter()
        .count();

    let squares = (0..10)
        .map(|n| n * n)
        .sum::<u32>();

    let longest = orders
        .iter()
        .flat_map(|order| order.lines())
        .filter(|line| line.visible)
        .enumerate()
        .skip(1)
        .max_by_key(|(_, line)| line.len());

    Ok(Report { total, request, short, squares, longest })
}
