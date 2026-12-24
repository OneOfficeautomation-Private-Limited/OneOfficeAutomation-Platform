"""Cases for the datetime group: the samples (fuller converter) and hand-written cases for what they miss."""
from helpers_core import resample


def add(ua):
    resample(ua)

    def both(x):   # without One CommandCenter the calendar cannot be asked for; with it, there is none of that name
        if isinstance(x, dict):
            if x.get("codes") == ["DATETIME.NO_COMMAND_CENTER"]:
                x["codes"] = ["DATETIME.NO_COMMAND_CENTER", "DATETIME.CALENDAR_NOT_FOUND"]
            for v in x.values():
                both(v)
        elif isinstance(x, list):
            for v in x:
                both(v)
    both(ua.f.steps)
