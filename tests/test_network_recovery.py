"""Failure recovery using both real application jars and PostgreSQL.

The fault proxy forwards identity to the real resource application and selectively
fails restriction responses. A separate workflow schema prevents contamination.
Opt in with CAMPUS_BASE_URL and CAMPUS_NETWORK_TEST=1 on scripts/dev.sh stack.
"""
import datetime as dt
import http.server
import json
import os
from pathlib import Path
import socket
import subprocess
import threading
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
import uuid

from test_system_http import Client, BASE_URL, SHANGHAI

ROOT = Path(__file__).resolve().parents[1]


class FaultProxy(http.server.BaseHTTPRequestHandler):
    mode = "normal"
    upstream = "http://127.0.0.1:8081"
    def log_message(self, *args):
        pass
    def do_GET(self):
        self.forward()
    def do_POST(self):
        self.forward()
    def do_PUT(self):
        self.forward()
    def forward(self):
        data = self.rfile.read(int(self.headers.get("Content-Length", "0"))) or None
        restriction = self.path.startswith("/internal/v1/restrictions/")
        if restriction and self.mode == "unavailable":
            self.failure()
            return
        headers = {key: value for key, value in self.headers.items()
                   if key.lower() not in ("host", "content-length", "connection")}
        request = urllib.request.Request(self.upstream + self.path, data=data, headers=headers, method=self.command)
        try:
            result = urllib.request.urlopen(request, timeout=15)
        except urllib.error.HTTPError as error:
            result = error
        with result:
            body = result.read()
            status = result.status
            content_type = result.headers.get("Content-Type", "application/json")
        if restriction and self.mode == "response-lost" and status < 300:
            # The real resource transaction has committed. Close without any response.
            self.close_connection = True
            self.connection.shutdown(socket.SHUT_RDWR)
            self.connection.close()
            return
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
    def failure(self):
        body = json.dumps({"code": "TEST_UNAVAILABLE", "message": "资源服务暂时不可用", "requestId": "fault-test"}).encode()
        self.send_response(503)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


@unittest.skipUnless(BASE_URL and os.environ.get("CAMPUS_NETWORK_TEST") == "1", "opt in CAMPUS_NETWORK_TEST=1 on actual local stack")
class RealNetworkRecovery(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.schema = "workflow_fault_" + uuid.uuid4().hex[:10]
        cls.schema_created = False
        cls.source_ids = []
        cls.repair_ids = []
        cls.room_ids = []
        cls.addClassCleanup(cls.cleanup)
        cls.proxy = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FaultProxy)
        threading.Thread(target=cls.proxy.serve_forever, daemon=True).start()
        cls.env = os.environ.copy()
        for line in (ROOT / ".local/dev.env").read_text().splitlines():
            if "=" in line:
                key, value = line.split("=", 1)
                cls.env[key] = value
        cls.sql("CREATE SCHEMA %s AUTHORIZATION campus_workflow" % cls.schema)
        cls.schema_created = True
        cls.env.update({"DB_URL": "jdbc:postgresql://127.0.0.1:%s/campus?currentSchema=%s" % (cls.env.get("DB_PORT", "54329"), cls.schema),
                        "DB_USERNAME": "campus_workflow", "DB_PASSWORD": cls.env["WORKFLOW_DB_PASSWORD"],
                        "RESOURCE_URL": "http://127.0.0.1:%s" % cls.proxy.server_port, "RETRY_DELAY_MS": "250",
                        "M2_EXPIRY_SCAN_MS": "250", "M3_REPAIR_SCAN_MS": "250"})
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            cls.port = listener.getsockname()[1]
        cls.log = open(ROOT / ".local/fault-workflow.log", "a")
        cls.launch()
        # Source IDs must be unique across the deliberately isolated test workflow.
        sequence_start = int(uuid.uuid4().hex[:7], 16) + 1000000000
        for table in ("classroom_applications", "repair_orders"):
            cls.sql("SELECT setval(pg_get_serial_sequence('%s.%s','id'), %s)" % (cls.schema, table, sequence_start))
        cls.admin = Client("admin")
        cls.student = Client("student")
        cls.technician = Client("technician")

    @classmethod
    def sql(cls, query):
        return subprocess.run(["docker", "exec", os.environ.get("CAMPUS_DB_CONTAINER", "campus-dev-db-1"), "psql", "-v", "ON_ERROR_STOP=1", "-U", "campus_owner", "-d", "campus", "-tAc", query],
                              check=True, capture_output=True, text=True).stdout.strip()
    @classmethod
    def launch(cls):
        java = "java"
        if os.name == "posix" and os.uname().sysname == "Darwin":
            java_home = subprocess.check_output(["/usr/libexec/java_home", "-v", "21"], text=True).strip()
            java = java_home + "/bin/java"
        cls.process = subprocess.Popen([java, "-jar", str(ROOT / "backend/workflow-app/target/workflow-app-0.1.0.jar"),
            "--server.port=%s" % cls.port, "--spring.flyway.schemas=%s" % cls.schema,
            "--spring.flyway.default-schema=%s" % cls.schema,
            "--spring.datasource.hikari.connection-init-sql=SET search_path TO %s" % cls.schema],
            env=cls.env, stdout=cls.log, stderr=subprocess.STDOUT)
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            if cls.process.poll() is not None:
                raise RuntimeError("fault workflow startup failed, see .local/fault-workflow.log")
            try:
                with urllib.request.urlopen("http://127.0.0.1:%s/actuator/health" % cls.port, timeout=1) as response:
                    if response.status == 200:
                        return
            except (urllib.error.URLError, TimeoutError):
                time.sleep(0.2)
        raise RuntimeError("fault workflow health timeout")
    @classmethod
    def stop(cls):
        cls.process.terminate()
        try:
            cls.process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            cls.process.kill()
            cls.process.wait(timeout=5)
    @classmethod
    def cleanup(cls):
        # unittest calls class cleanup even if setUpClass fails partway through.
        if hasattr(cls, "process") and cls.process.poll() is None:
            cls.stop()
        if hasattr(cls, "log"):
            cls.log.close()
        if hasattr(cls, "proxy"):
            cls.proxy.shutdown()
            cls.proxy.server_close()
        # Remove only this class's generated resource fixtures after stopping retries.
        # Otherwise a dropped workflow schema would leave orphaned active restrictions.
        if cls.source_ids:
            ids = ",".join(str(value) for value in cls.source_ids)
            cls.sql("DELETE FROM resource.audit_logs WHERE object_type='M2' AND object_id IN (%s); DELETE FROM resource.restrictions WHERE source_type='M2' AND source_id IN (%s)" % (ids, ids))
        if cls.repair_ids:
            ids = ",".join(str(value) for value in cls.repair_ids)
            cls.sql("DELETE FROM resource.audit_logs WHERE object_type='M3' AND object_id IN (%s); DELETE FROM resource.restrictions WHERE source_type='M3' AND source_id IN (%s)" % (ids, ids))
        if cls.room_ids:
            ids = ",".join(str(value) for value in cls.room_ids)
            cls.sql("DELETE FROM resource.audit_logs WHERE object_type='classroom' AND object_id IN (%s); DELETE FROM resource.classrooms WHERE id IN (%s)" % (ids, ids))
        if cls.schema_created:
            cls.sql("DROP SCHEMA IF EXISTS %s CASCADE" % cls.schema)
        FaultProxy.mode = "normal"

    def tearDown(self):
        FaultProxy.mode = "normal"

    def request(self, method, path, body=None, key=None, client=None):
        client = client or self.admin
        headers = {"X-CSRF-TOKEN": client.csrf, "Content-Type": "application/json"}
        if key:
            headers["Idempotency-Key"] = key
        request = urllib.request.Request("http://127.0.0.1:%s/api/v1%s" % (self.port, path),
                 headers=headers, data=None if body is None else json.dumps(body).encode(), method=method)
        try:
            result = client.opener.open(request, timeout=20)
        except urllib.error.HTTPError as error:
            result = error
        with result:
            content = result.read()
            return result.status, json.loads(content) if content else None
    def application(self):
        status, room = self.admin.request("POST", "/admin/classrooms", {"name": "网络恢复-" + uuid.uuid4().hex[:8],
            "building": "测试楼", "floor": 1, "department": None, "openTime": "08:00", "closeTime": "22:00", "enabled": True})
        self.assertIn(status, (200, 201), room)
        self.room_ids.append(room["id"])
        start = (dt.datetime.now(SHANGHAI) + dt.timedelta(days=3)).replace(hour=14, minute=0, second=0, microsecond=0)
        status, record = self.request("POST", "/classroom-applications", {"classroomId": room["id"],
            "startTime": start.isoformat(), "endTime": (start + dt.timedelta(hours=1)).isoformat(), "purpose": "实际HTTP故障恢复"})
        self.assertEqual(status, 201, record)
        self.source_ids.append(record["id"])
        if record.get("totalSteps", 1) > 1:
            status, record = self.request("POST", "/classroom-applications/%s/approve" % record["id"],
                                          {"comment": "初审通过", "revision": record["revision"]})
            self.assertEqual(status, 200, record)
            self.assertEqual(record["currentStep"], 2)
        return record
    def eventually_approved(self, application):
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            status, records = self.request("GET", "/classroom-applications")
            self.assertEqual(status, 200)
            record = next(row for row in records if row["id"] == application["id"])
            if record["status"] == "APPROVED":
                return record
            time.sleep(0.2)
        self.fail("outbox did not recover to APPROVED")
    def source_count(self, application):
        return int(self.sql("SELECT count(*) FROM resource.restrictions WHERE source_type='M2' AND source_id=%s AND active" % application["id"]))

    def repair(self, technician=None):
        technician = technician or self.technician
        status, room = self.admin.request("POST", "/admin/classrooms", {
            "name": "M3网络恢复-" + uuid.uuid4().hex[:8], "building": "测试楼", "floor": 1,
            "department": None, "openTime": "08:00", "closeTime": "22:00", "enabled": True})
        self.assertIn(status, (200, 201), room)
        self.room_ids.append(room["id"])
        status, record = self.request("POST", "/repair-orders", {
            "classroomId": room["id"], "description": "M3真实网络故障"}, client=self.student)
        self.assertEqual(status, 201, record)
        self.repair_ids.append(record["id"])
        status, record = self.request("POST", "/repair-orders/%s/assign" % record["id"],
                                      {"technicianId": technician.user["id"]})
        self.assertEqual(status, 200, record)
        return record

    def eventually_repair(self, repair, expected):
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            status, records = self.request("GET", "/repair-orders?pageSize=200")
            self.assertEqual(status, 200, records)
            record = next(row for row in records if row["id"] == repair["id"])
            if record["status"] == expected:
                return record
            time.sleep(0.2)
        self.fail("M3 did not recover to " + expected)

    def repair_source_count(self, repair):
        return int(self.sql("SELECT count(*) FROM resource.restrictions WHERE source_type='M3' AND source_id=%s AND active" % repair["id"]))

    def test_M3_start_503_and_acceptance_response_loss_recover_after_real_restarts(self):
        repair = self.repair()
        path = "/repair-orders/%s" % repair["id"]
        FaultProxy.mode = "unavailable"
        status, record = self.request("POST", path + "/start", {}, key=uuid.uuid4().hex, client=self.technician)
        self.assertEqual(status, 202, record)
        self.assertEqual(record["pendingAction"], "START")
        self.assertEqual(self.repair_source_count(repair), 0)
        self.stop()
        FaultProxy.mode = "normal"
        self.launch()
        self.eventually_repair(repair, "IN_PROGRESS")
        self.assertEqual(self.repair_source_count(repair), 1)
        self.assertEqual(self.request("POST", path + "/complete", {"note": "已修复"}, client=self.technician)[0], 200)
        FaultProxy.mode = "response-lost"
        status, record = self.request("POST", path + "/accept", {}, key=uuid.uuid4().hex)
        self.assertEqual(status, 202, record)
        self.assertEqual(record["pendingAction"], "ACCEPT")
        self.assertEqual(self.repair_source_count(repair), 0)
        self.stop()
        FaultProxy.mode = "normal"
        self.launch()
        self.eventually_repair(repair, "ACCEPTED")
        self.assertEqual(self.repair_source_count(repair), 0)
        self.assertEqual(int(self.sql("SELECT version FROM resource.restrictions WHERE source_type='M3' AND source_id=%s" % repair["id"])), 2)
        self.assertEqual(int(self.sql("SELECT count(*) FROM resource.audit_logs WHERE object_type='M3' AND object_id=%s" % repair["id"])), 2)

    def test_M3_committed_start_recovers_after_technician_is_disabled(self):
        username = "retry_tech_" + uuid.uuid4().hex[:8]
        profile = {"displayName": "恢复测试维修员", "department": None, "roles": ["TECHNICIAN"]}
        status, account = self.admin.request("POST", "/admin/accounts", {
            **profile, "username": username, "password": "Campus123!", "enabled": True})
        self.assertEqual(status, 201, account)
        account_path = "/admin/accounts/%s" % account["id"]
        self.addCleanup(self.admin.request, "PUT", account_path, {**profile, "enabled": False})
        technician = Client(username)
        repair = self.repair(technician)
        room = repair["classroomId"]
        status, seat = self.admin.request("POST", "/admin/classrooms/%s/seats" % room,
                                          {"label": "A01", "hasPower": False, "enabled": True})
        self.assertIn(status, (200, 201), seat)
        self.addCleanup(self.sql, "DELETE FROM resource.seats WHERE id=%s" % seat["id"])

        FaultProxy.mode = "response-lost"
        status, record = self.request("POST", "/repair-orders/%s/start" % repair["id"],
                                      {}, key=uuid.uuid4().hex, client=technician)
        self.assertEqual(status, 202, record)
        self.assertEqual(record["pendingAction"], "START")
        self.assertEqual(self.repair_source_count(repair), 1)
        self.stop()
        status, account = self.admin.request("PUT", account_path, {**profile, "enabled": False})
        self.assertEqual(status, 200, account)
        self.assertFalse(account["enabled"])
        FaultProxy.mode = "normal"
        self.launch()
        self.eventually_repair(repair, "IN_PROGRESS")
        self.assertEqual(self.repair_source_count(repair), 1)

        start = (dt.datetime.now(SHANGHAI) + dt.timedelta(days=3)).replace(hour=14, minute=0, second=0, microsecond=0)
        query = urllib.parse.urlencode({"classroomId": room, "startTime": start.isoformat(),
                                        "endTime": (start + dt.timedelta(hours=1)).isoformat()})
        status, seats = self.student.request("GET", "/seats/availability?" + query)
        self.assertEqual(status, 200, seats)
        self.assertEqual(len(seats), 1)
        self.assertFalse(seats[0]["available"])
        self.assertIn("M3", seats[0]["restrictionTypes"])

    def test_M3_timeout_scanning_survives_process_restart_without_releasing_maintenance(self):
        repair = self.repair()
        self.assertEqual(self.request("POST", "/repair-orders/%s/start" % repair["id"], {}, client=self.technician)[0], 200)
        self.stop()
        self.sql("UPDATE %s.repair_orders SET repair_deadline=CURRENT_TIMESTAMP-INTERVAL '1 day' WHERE id=%s" % (self.schema, repair["id"]))
        self.launch()
        deadline = time.monotonic() + 20
        events = []
        while time.monotonic() < deadline:
            status, records = self.request("GET", "/repair-orders/escalations?pageSize=200")
            self.assertEqual(status, 200, records)
            events = [record for record in records if record["repairId"] == repair["id"]]
            if events:
                break
            time.sleep(0.2)
        self.assertEqual(len(events), 1)
        self.assertEqual(events[0]["notificationStatus"], "AVAILABLE")
        self.assertEqual(self.repair_source_count(repair), 1)
        self.stop()
        self.launch()
        self.eventually_repair(repair, "IN_PROGRESS")
        status, records = self.request("GET", "/repair-orders/escalations?pageSize=200")
        self.assertEqual(status, 200, records)
        self.assertEqual(sum(record["repairId"] == repair["id"] for record in records), 1)
        self.assertEqual(self.repair_source_count(repair), 1)

    def test_T15_real_resource_unavailable_then_restart_recovers(self):
        application = self.application()
        FaultProxy.mode = "unavailable"
        status, record = self.request("POST", "/classroom-applications/%s/approve" % application["id"], {"comment": "通过", "revision": application["revision"]})
        self.assertEqual(status, 202, record)
        self.assertEqual(record["status"], "PROCESSING")
        self.assertEqual(self.source_count(application), 0)
        self.stop()
        FaultProxy.mode = "normal"
        self.launch()
        self.eventually_approved(application)
        self.assertEqual(self.source_count(application), 1)

    def test_T15_real_resource_committed_response_lost_retries_once(self):
        application = self.application()
        FaultProxy.mode = "response-lost"
        status, record = self.request("POST", "/classroom-applications/%s/approve" % application["id"], {"comment": "通过", "revision": application["revision"]}, key=uuid.uuid4().hex)
        self.assertEqual(status, 202, record)
        self.assertEqual(record["status"], "PROCESSING")
        self.assertEqual(self.source_count(application), 1)
        FaultProxy.mode = "normal"
        self.eventually_approved(application)
        self.assertEqual(self.source_count(application), 1)
        self.assertEqual(self.request("POST", "/classroom-applications/%s/withdraw" % application["id"], {})[0], 200)
        self.assertEqual(self.source_count(application), 0)

    def test_M2_expired_processing_releases_even_after_applicant_is_disabled(self):
        username = "expire_app_" + uuid.uuid4().hex[:8]
        profile = {"displayName": "超时补偿测试申请人", "department": "CS", "roles": ["APPLICANT"]}
        status, account = self.admin.request("POST", "/admin/accounts", {
            **profile, "username": username, "password": "Campus123!", "enabled": True})
        self.assertEqual(status, 201, account)
        account_path = "/admin/accounts/%s" % account["id"]
        self.addCleanup(self.admin.request, "PUT", account_path, {**profile, "enabled": False})
        applicant = Client(username)

        status, room = self.admin.request("POST", "/admin/classrooms", {
            "name": "M2超时补偿-" + uuid.uuid4().hex[:8], "building": "测试楼", "floor": 1,
            "department": "CS", "openTime": "08:00", "closeTime": "22:00", "enabled": True})
        self.assertIn(status, (200, 201), room)
        self.room_ids.append(room["id"])
        start = (dt.datetime.now(SHANGHAI) + dt.timedelta(days=3)).replace(hour=14, minute=0, second=0, microsecond=0)
        status, record = self.request("POST", "/classroom-applications", {
            "classroomId": room["id"], "startTime": start.isoformat(),
            "endTime": (start + dt.timedelta(hours=1)).isoformat(), "purpose": "停用申请人超时释放"},
            client=applicant)
        self.assertEqual(status, 201, record)
        self.source_ids.append(record["id"])
        if record.get("totalSteps", 1) > 1:
            status, record = self.request("POST", "/classroom-applications/%s/approve" % record["id"],
                                          {"comment": "初审通过", "revision": record["revision"]})
            self.assertEqual(status, 200, record)

        FaultProxy.mode = "response-lost"
        status, record = self.request("POST", "/classroom-applications/%s/approve" % record["id"],
                                      {"comment": "终审通过", "revision": record["revision"]}, key=uuid.uuid4().hex)
        self.assertEqual(status, 202, record)
        self.assertEqual(self.source_count(record), 1)
        self.stop()
        status, updated = self.admin.request("PUT", account_path, {**profile, "enabled": False})
        self.assertEqual(status, 200, updated)
        self.sql("UPDATE %s.classroom_applications SET approval_deadline=CURRENT_TIMESTAMP-INTERVAL '1 minute' WHERE id=%s"
                 % (self.schema, record["id"]))
        FaultProxy.mode = "normal"
        self.launch()
        deadline = time.monotonic() + 25
        while time.monotonic() < deadline:
            status, records = self.request("GET", "/classroom-applications?pageSize=200")
            self.assertEqual(status, 200, records)
            current = next(row for row in records if row["id"] == record["id"])
            if current["status"] == "EXPIRED":
                break
            time.sleep(0.2)
        else:
            self.fail("M2 expired application did not release after applicant was disabled")
        self.assertEqual(self.source_count(record), 0)
        self.assertEqual(int(self.sql("SELECT version FROM resource.restrictions WHERE source_type='M2' AND source_id=%s" % record["id"])), 2)


if __name__ == "__main__":
    unittest.main(verbosity=2)
