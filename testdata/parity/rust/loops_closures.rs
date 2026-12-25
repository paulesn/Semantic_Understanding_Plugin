/// Finds the first cell that repeats.
fn find_repeat(grid: &Grid) -> Option<Cell> {
    let mut seen = HashSet::new();
    'rows: for (index, (label, row)) in grid.labelled_rows(Order::RowMajor).skip(1) {
        // Blank cells end the row
        for cell in row {
            if cell.is_blank() {
                continue 'rows;
            }
            if !seen.insert(cell.id) {
                return Some(*cell);
            }
        }
        if index > MAX_ROWS { break 'rows; }
    }
    None
}

fn drain(queue: &mut Queue) -> usize {
    let mut handled = 0;
    while let Some(job) = queue.pop() {
        handled += job.run();
    }
    while queue.is_locked() { spin_loop(); }
    'idle: while handled < queue.expected() {
        if queue.is_closed() { break 'idle; }
    }

    // Wait for stragglers
    let last = loop {
        match queue.poll() {
            Some(job) => break job.run(),
            None => continue,
        }
    };
    handled + last
}

fn install(registry: &mut Registry, prefix: String) {
    registry.on_change(move |event: &Event| -> bool {
        println!("{prefix}: {event:?}");
        true
    });

    registry.on_error(|error|
        eprintln!("{error}"));

    // Compare by priority first
    let compare = |a: &Job, b: &Job| {
        // Higher priority wins
        let order = b.priority.cmp(&a.priority);
        order.then(a.id.cmp(&b.id))
    };
    registry.sort_by(compare);

    registry.each(
        |slot| unsafe {
            slot.reset_unchecked();
        },
    );
    registry.fold(|left, right| match left {
        Some(value) => value,
        None => right,
    });
}
