# ------------------------------------------------
# Section
# ------------------------------------------------

# ------------------------------------------------
# Loads a file and
# parses it.
# ------------------------------------------------
def load(path):
    try:
        return parse(path)
    # --------------------
    # Falls back to an empty file
    # noqa: BLE001
    # --------------------
    except Exception as error:
        # --------------------
        # Says what happened
        # --------------------
        if error.args:
            print(error)
    # ====================
    finally:
        close(path)


################################################
def undocumented(rows):
    ################
    # Sends the rows
    ################
    for row in rows:
        row.send()


# ================================================
class Ruled:
    """
    ----------
    Keeps rows.
    ----------
    """

    # ----
    @property
    def count(self):
        return len(self.rows)
