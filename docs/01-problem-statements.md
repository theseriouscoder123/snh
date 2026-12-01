# 01 — Problem statements in play

Paraphrased from https://snh.hiringspectov.com/tracks/app-dev/ (read the original for exact wording).
The App Dev track lists 5 PSs: AD-01 ContextOS, AD-02 HapticLang, AD-03 BatteryTwin, **AD-04 DeviceMesh**, AD-05 LifeCache.
**Chosen: AD-04 DeviceMesh** (see `DECISIONS.md` D-001).

---

## SNH-AD-04 — DeviceMesh: phones that cooperatively become one computer

**Problem.** Every phone has a CPU, GPU, camera, mic, sensors, storage and a network connection, yet apps treat each phone as an isolated unit.

**Challenge.** Build a secure system where several nearby phones temporarily form a cooperative computing and sensing mesh
and together run **one distributed application**. Their example: Phone A gives GPU, B gives camera, C gives mic, D gives network.

**Must handle:** device discovery · capability negotiation · task partitioning · latency · intermittent connectivity ·
privacy · device failure · workload migration.

**Expected output: a functional prototype showing:**
- [ ] Multi-device discovery
- [ ] Capability exchange
- [ ] Workload distribution
- [ ] Distributed execution
- [ ] Device failure handling
- [ ] Result aggregation
- [ ] Security controls

**What judges will probably look for:** phones visibly sharing one task, a node killed mid-run with the work migrating,
and numbers (speed-up vs a single phone, recovery time, latency).

