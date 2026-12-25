def report(orders, customers):
    # Names of everybody who still owes money
    debtors = [
        customer.name
        for customer in customers
        if customer.balance < 0
        if not customer.is_test
    ]

    totals = {
        order.id: sum(line.price for line in order.lines)
        for order in orders
        if order.is_paid  # drafts have no total
    }
    regions = {
        customer.region
        for customer in customers
    }
    cells = [
        cell
        for row in table.rows
        for cell in row.cells
        if cell
    ]
    short = [order for order in orders]

    # Cheapest first
    ranking = sorted(
        (
            order
            for order in orders
            if order.total
        ),
        key=lambda order: order.total,
    )

    has_overdue = any(
        order.is_overdue for order in orders
    )
    matrix = [[
        cell * 2
        for cell in row
    ] for row in cells]
    return ", ".join(
        f"{region}: {len(debtors)}"
        for region in regions
    )


def compare(before, after):
    changes = merge([
        item.key
        for item in before
    ], [
        item.key
        for item in after
    ])
    words = {
        word: len(word)
        for word in sorted(set(before.description.lower().split()))
        if word not in STOP_WORDS and len(word) > 3
    }
    return changes, words


async def fetch_all(urls):
    pages = [
        await page.text()
        async for page in crawl(urls)
        if page.ok
    ]
    return pages
