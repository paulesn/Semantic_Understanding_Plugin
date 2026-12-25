fn reduce(mut n: i64, mut d: i64) -> (i64, i64) {
    let reduced = loop {
        let k = gcd(n, d);
        if k == 1 {
            break (n, d);
        }
        n /= k;
        d /= k;
    };
    return (reduced.0, reduced.1);
}

fn search(grid: &[Vec<i64>], needle: i64) -> Option<(usize, usize)> {
    let found = 'rows: loop {
        for (y, row) in grid.iter().enumerate() {
            for (x, cell) in row.iter().enumerate() {
                if *cell == needle {
                    break 'rows Some((x, y));
                }
                if *cell < 0 {
                    break 'rows (None);
                }
            }
        }
        break 'rows None;
    };
    found
}

fn values(items: &[i64], start: &i64) -> i64 {
    let a = loop {
        break -1;
    };
    let b = loop {
        break *start + 2;
    };
    let c = loop {
        break &items[0];
    };
    let d = loop {
        break (a + b) * 2;
    };
    let e = loop {
        break (a, b).0;
    };
    let f = loop {
        break match items {
            [] => break,
            _ => continue,
        };
    };
    a + b + c + d + e
}
