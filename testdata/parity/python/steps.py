# -*- coding: utf-8 -*-
# Import orders from the shop.
def import_orders(client, db):
    # @step(io): Download the open orders
    # Only the last week is fetched, older
    # @desc: orders were imported already.
    page = client.get("/orders#open")  # paginated
    for order in page:
        order.fetch_details()
    # @end

    # @step(validation): Skip broken orders
    valid = [
        order
        for order in page
        if order.is_valid  # see "is_valid"
    ]
    # noqa: E800
    # @end

    # @step: Store everything
    # In a single transaction
    with db.transaction():
        for order in valid:
            # @step(error): Report duplicates
            if order.id in db:
                log("dup # %s", order.id)
            # @end
    # @end


# region Formatting

# ---------------------------------
# Render a price for the invoice.
# ---------------------------------
def format_price(cents):  # type: ignore
    marker = '# @step: not a marker'
    return f"{cents / 100:.2f} € {marker}"  # noqa: E501


# type: ignore
def format_name(name):
    #: Kept short for the label printer
    limit = 20

    # region Shorten
    if len(name) > limit:
        name = name[:limit - 1] + "…"
    # endregion
    return name

# endregion
