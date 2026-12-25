def report(items, base):
    total = base + \
        sum([
            item.price
            for item in items
        ])
    return f"""
        {total}: {[
            item.name
            for item in items
        ]}
    """


def show(orders):
    for name in [
        order.name
        for order in orders
    ]:
        print(name)
