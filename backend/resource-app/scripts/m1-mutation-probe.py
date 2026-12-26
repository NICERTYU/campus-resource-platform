#!/usr/bin/env python3
"""Run independent M1 mutations together in a disposable copy, then verify clean sources."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET

backend = Path(__file__).resolve().parents[2]
wrapper = backend / ("mvnw.cmd" if os.name == "nt" else "mvnw")
cases = [
    ("ResourceService", "if (duplicate) throw", "if (false) throw",
     "reuseRejectsOverlappingBookingsButAcceptsAdjacentOnes", "Expected cn.campus.resource.ApiError"),
    ("ReservationNotifications", "? < r.start_time", "? <= r.start_time",
     "startAndDeadlineAreExclusiveForLateScans", "expected: <SKIPPED> but was: <SENT>"),
    ("ReservationEmailDispatcher", "if (claim.attempt() >= 3)", "if (claim.attempt() >= 2)",
     "emailFailureStopsAtThreeAttemptsAndPreservesInbox", "expected: <3> but was: <2>"),
    ("ReservationStatistics", "var room = merge(wholeRoom);", "var room = wholeRoom;",
     "operationalStatisticsUseFullCountsClippedHoursAndMergedMaintenance",
     "expected: <36.0> but was: <48.0>"),
    ("ReservationStatistics", "if (seatId == null) wholeRoom.add(span);",
     "if (seatId == null || enabled) wholeRoom.add(span);",
     "singleSeatRepairDoesNotChargeAnEntireClassroom", "expected: <2.0> but was: <48.0>"),
]
tests = "ResourceIntegrationTest#" + "+".join(case[3] for case in cases)
output = backend / "resource-app/target"
output.mkdir(exist_ok=True)


def run(app, phase):
    log = output / f"m1-{phase}.log"
    with log.open("wb") as stream:
        result = subprocess.run([str(wrapper), "-q", "-f", str(app / "pom.xml"),
                                 f"-Dtest={tests}", "clean", "test"], cwd=backend,
                                stdout=stream, stderr=subprocess.STDOUT)
    report = app / "target/surefire-reports/TEST-cn.campus.resource.ResourceIntegrationTest.xml"
    if not report.exists():
        raise RuntimeError(f"Missing test report. See {log}")
    suite = ET.parse(report).getroot()
    if suite.get("errors") != "0" or suite.get("skipped") != "0" or len(suite.findall("testcase")) != len(cases):
        raise RuntimeError(f"Unexpected test execution. See {log}")
    broken = phase == "broken"
    if (result.returncode != 0) != broken:
        raise RuntimeError(f"Unexpected Maven result. See {log}")
    for _, _, _, name, expected in cases:
        case = suite.find(f"testcase[@name='{name}']")
        if case is None or (broken and expected not in case.findtext("failure", "")):
            raise RuntimeError(f"Unexpected assertion in {name}. See {log}")
        print(f"{phase}: {name} matched expected result")


with tempfile.TemporaryDirectory() as tmp:
    project = Path(tmp)
    app = project / "resource-app"
    shutil.copy(backend / "pom.xml", project)
    shutil.copytree(backend / "resource-app", app, ignore=shutil.ignore_patterns("target"))
    sources = app / "src/main/java/cn/campus/resource"
    for filename, anchor, replacement, _, _ in cases:
        path = sources / (filename + ".java")
        code = path.read_text(encoding="utf-8")
        if code.count(anchor) != 1:
            raise RuntimeError(f"Mutation requires a unique anchor in {filename}")
        path.write_text(code.replace(anchor, replacement), encoding="utf-8")
    run(app, "broken")
    shutil.copytree(backend / "resource-app/src", app / "src", dirs_exist_ok=True)
    run(app, "restored")
