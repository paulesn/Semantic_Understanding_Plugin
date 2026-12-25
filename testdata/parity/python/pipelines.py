import pandas as pd


def monthly_revenue(path):
    # Revenue per month, newest first
    revenue = (
        pd.read_csv(path)
        .query("status == 'paid'")  # refunds are separate
        .assign(month=lambda df: df["date"].dt.month)
        .groupby("month")["amount"]
        .sum()
        .sort_index(ascending=False)
    )
    summary = revenue.groupby("quarter").agg(
        total=("amount", "sum"),
        mean=("amount", "mean"),
    ).reset_index()
    return summary


def active_users(session, since):
    return session.query(User) \
        .filter(User.last_login > since) \
        .order_by(User.name) \
        .all()


async def latest(session, limit):
    result = await (
        session.scalars(select(Event))
        .unique()
        .fetchmany(limit)
    )
    values = (await session.execute(query)).scalars() \
        .partitions(100)[0] \
        .rows
    return result, values


def not_pipelines(client, url):
    logging.getLogger(__name__).info(
        "Requesting %s",
        url,
    )
    response = client.get(
        url,
        timeout=3,
    )
    name = (url.removeprefix("https://")
            .strip("/"))
    return response.json()["items"][0]["name"].strip().lower() + name
