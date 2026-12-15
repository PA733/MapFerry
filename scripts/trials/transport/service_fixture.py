"""Add deterministic supplier replies to a temporary transport exercise build."""
import shutil
from pathlib import Path


def install(main):
    ipc = Path(main) / "java/com/ypemc/mapferry/ipc"
    service = ipc / "SearchService.java"
    code = service.read_text(encoding="utf-8")
    anchor = "            if (!job.currentSearch()) return;\n            SearchClient.Scope scope;"
    if code.count(anchor) != 1:
        raise ValueError("Cannot identify the authorized search dispatch in SearchService")
    code = code.replace(anchor, "            if (!job.currentSearch()) return;\n"
                        "            if (!suggesting && TransportServiceFixture.handle(query, request, reply)) return;\n"
                        "            SearchClient.Scope scope;")
    service.write_text(code, encoding="utf-8")
    shutil.copyfile(Path(__file__).with_name("TransportServiceFixture.java"), ipc / "TransportServiceFixture.java")
