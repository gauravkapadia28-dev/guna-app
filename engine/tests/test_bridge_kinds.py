import json
from pathlib import Path

from guna_engine import bridge

CATALOGUE = Path(__file__).resolve().parents[2] / "data" / "kinds" / "entry_kinds.json"


def test_kinds_list_returns_the_catalogue() -> None:
    request = json.dumps({"v": 1, "id": "k1", "op": "kinds.list", "args": {}})

    response = json.loads(bridge.handle(request))

    catalogue = json.loads(CATALOGUE.read_text(encoding="utf-8"))
    assert response["ok"] is True
    assert response["result"] == {"version": catalogue["version"], "kinds": catalogue["kinds"]}
