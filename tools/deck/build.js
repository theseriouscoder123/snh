// PhoneNix deck, explainer-video style: every slide is a "scene" with a narrated headline, one illustration built
// from the app's own visual language (phones in their colours, linked like the logo's orange nodes), a subtitle line
// and a video scrubber showing where we are in the story. Order follows the SNH'26 PPT format (01–05 + checklist).
const pptxgen = require("pptxgenjs");
const path = require("path");
const { applyTheme } = require(process.env.PPTX_SKILL + "/scripts/apply_theme.js");

const IMG = (n) => path.join(__dirname, "img", n);
const W = 13.333, H = 7.5, M = 0.6;

// PhoneNix dark theme (app/lib/ui/theme.dart) and the phone palette (engine/jobs.dart).
const COL = {
  bg: "111316", low: "171A1E", card: "1C1F24", high: "22262C", highest: "2B3037", line: "30353C", outline: "6B727C",
  text: "E9EBEE", muted: "A9AFB8", orange: "FF7A1A", orangeDim: "3D2410", orangeSoft: "FFC199", sim: "A99BFF", simDim: "2C2650",
  red: "FF6B6B", blue: "3A8FE8", green: "1A9758", pink: "D9559F", amber: "A87A00", black: "0B0D0F",
};
const THEME = {
  name: "PhoneNix",
  headFontFace: "Manrope ExtraBold",
  bodyFontFace: "Manrope",
  colors: {
    dk1: COL.bg, lt1: COL.text, dk2: COL.card, lt2: COL.muted,
    accent1: COL.orange, accent2: COL.blue, accent3: COL.green, accent4: COL.pink, accent5: COL.amber, accent6: COL.sim,
    hlink: COL.orange, folHlink: COL.orangeSoft,
  },
};
const MONO = "Roboto Mono";

const pres = new pptxgen();
pres.layout = "LAYOUT_WIDE";
pres.author = "Archit Dandavate";
pres.title = "PhoneNix: SNH-AD-04 DeviceMesh";
pres.theme = { headFontFace: THEME.headFontFace, bodyFontFace: THEME.bodyFontFace };

// ---- Layouts: the frame of a scene. Content is composed per slide. ----
const tagPh = { placeholder: { options: { name: "tag", type: "body", x: M, y: 0.42, w: 9, h: 0.32, fontFace: MONO, fontSize: 11, color: COL.orange, bold: true, charSpacing: 2, margin: 0, valign: "middle" }, text: "" } };
const titlePh = (w) => ({ placeholder: { options: { name: "title", type: "title", x: M, y: 0.82, w, h: 1.25, fontFace: THEME.headFontFace, fontSize: 34, color: COL.text, margin: 0, align: "left", valign: "top", lineSpacingMultiple: 0.95 }, text: "" } });
pres.defineSlideMaster({ title: "Scene wide", background: { color: COL.bg }, objects: [tagPh, titlePh(12.1)] });
pres.defineSlideMaster({ title: "Scene left", background: { color: COL.bg }, objects: [tagPh, titlePh(6.9)] });
pres.defineSlideMaster({ title: "Opening", background: { color: COL.bg }, objects: [] });

// ---- The story's chapters, for the scrubber ----
const CHAPTERS = [
  { id: "01", name: "BASICS", from: 1 }, { id: "02", name: "PROBLEM", from: 2 }, { id: "03", name: "SOLUTION", from: 5 },
  { id: "04", name: "APP", from: 7 }, { id: "05", name: "IMPACT", from: 10 }, { id: "✓", name: "CHECKLIST", from: 14 },
];
const TOTAL = 15;
let sceneNo = 0;

function scrubber(s) {
  const x0 = M, x1 = W - M - 0.9, y = 7.02;
  const pos = (n) => x0 + ((n - 1) / (TOTAL - 1)) * (x1 - x0);
  const px = pos(sceneNo);
  s.addShape(pres.shapes.LINE, { x: x0, y, w: x1 - x0, h: 0, line: { color: COL.line, width: 2 }, objectName: "Scrubber track" });
  if (px > x0) s.addShape(pres.shapes.LINE, { x: x0, y, w: px - x0, h: 0, line: { color: COL.orange, width: 2 }, objectName: "Scrubber progress" });
  for (const c of CHAPTERS) {
    const cx = pos(c.from);
    const passed = sceneNo >= c.from;
    s.addShape(pres.shapes.OVAL, { x: cx - 0.04, y: y - 0.04, w: 0.08, h: 0.08, fill: { color: passed ? COL.orange : COL.outline }, line: { type: "none" }, objectName: `Chapter ${c.id}` });
    s.addText(`${c.id} ${c.name}`, { x: cx - 0.02, y: y + 0.08, w: 1.4, h: 0.24, fontFace: MONO, fontSize: 8, color: passed ? COL.muted : COL.outline, margin: 0, isTextBox: true });
  }
  s.addShape(pres.shapes.OVAL, { x: px - 0.09, y: y - 0.09, w: 0.18, h: 0.18, fill: { color: COL.orange }, line: { color: COL.bg, width: 2 }, objectName: "Playhead" });
  s.addText(`${String(sceneNo).padStart(2, "0")} / ${TOTAL}`, { x: x1 + 0.15, y: y - 0.13, w: 0.75, h: 0.26, fontFace: MONO, fontSize: 10, color: COL.muted, align: "right", margin: 0, isTextBox: true });
}

// The narration line, styled like video subtitles.
function caption(s, text) {
  const w = Math.min(11.8, 0.8 + text.length * 0.104);
  s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x: (W - w) / 2, y: 6.28, w, h: 0.46, fill: { color: "000000" }, line: { color: COL.line, width: 0.75 }, rectRadius: 0.08, objectName: "Subtitle" });
  s.addText(text, { x: (W - w) / 2, y: 6.28, w, h: 0.46, fontSize: 15, color: COL.text, align: "center", valign: "middle", margin: 0, isTextBox: true, objectName: "Subtitle text" });
}

function scene(master, section, tag, title) {
  sceneNo++;
  const opts = { masterName: master };
  if (section) { pres.addSection({ title: section }); }
  opts.sectionTitle = currentSection = section || currentSection;
  const s = pres.addSlide(opts);
  if (tag) s.addText(tag, { placeholder: "tag" });
  if (title) s.addText(title, { placeholder: "title" });
  return s;
}
let currentSection = null;

// ---- Visual vocabulary ----
// A phone, outlined in its mesh colour like the app's illustrations; the label sits under it.
function phone(s, { x, y, h, color, label, sub, screen, fill, glow }) {
  const w = h * 0.5;
  if (glow) s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x: x - 0.08, y: y - 0.08, w: w + 0.16, h: h + 0.16, fill: { color, transparency: 80 }, line: { type: "none" }, rectRadius: 0.2, objectName: `${label} glow` });
  s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x, y, w, h, fill: { color: fill || COL.card }, line: { color, width: 2.25 }, rectRadius: 0.14, objectName: `${label} phone` });
  s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x: x + w / 2 - 0.12, y: y + 0.07, w: 0.24, h: 0.05, fill: { color: COL.highest }, line: { type: "none" }, rectRadius: 0.025 });
  if (screen) screen(x + 0.09, y + 0.2, w - 0.18, h - 0.32);
  if (label) s.addText(label, { x: x - 0.5, y: y + h + 0.08, w: w + 1.0, h: 0.26, fontFace: MONO, fontSize: 10.5, color, align: "center", bold: true, margin: 0, isTextBox: true });
  if (sub) s.addText(sub, { x: x - 0.6, y: y + h + 0.32, w: w + 1.2, h: 0.26, fontSize: 10.5, color: COL.muted, align: "center", margin: 0, isTextBox: true });
  return { cx: x + w / 2, cy: y + h / 2, w, h, x, y };
}

// The logo's motif: an orange link with a node at each end.
function link(s, a, b, { color = COL.orange, width = 2, nodes = true, dash } = {}) {
  const x = Math.min(a[0], b[0]), y = Math.min(a[1], b[1]);
  const w = Math.abs(a[0] - b[0]), h = Math.abs(a[1] - b[1]);
  const flipV = (a[0] < b[0]) !== (a[1] < b[1]);
  s.addShape(pres.shapes.LINE, { x, y, w, h, flipV, line: { color, width, dashType: dash }, objectName: "Link" });
  if (nodes) for (const p of [a, b]) s.addShape(pres.shapes.OVAL, { x: p[0] - 0.07, y: p[1] - 0.07, w: 0.14, h: 0.14, fill: { color }, line: { color: COL.bg, width: 1 }, objectName: "Node" });
}

// A real screenshot in a device frame.
function screenshot(s, file, { x, y, h, label, ratio = 720 / 1496 }) {
  const w = h * ratio;
  s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x: x - 0.09, y: y - 0.09, w: w + 0.18, h: h + 0.18, fill: { color: COL.black }, line: { color: COL.highest, width: 1.5 }, rectRadius: 0.16, objectName: "Device frame" });
  s.addImage({ path: IMG(file), x, y, w, h, altText: label || file });
  return { x, y, w, h };
}

function badge(s, kind, x, y, text) {
  const real = kind === "real";
  const t = text || (real ? "REAL · measured on phones" : "SIMULATED · env=fake");
  const w = 0.35 + t.length * 0.085;
  s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x, y, w, h: 0.3, fill: { color: real ? COL.orangeDim : COL.simDim }, line: { type: "none" }, rectRadius: 0.15, objectName: "Evidence badge" });
  s.addText(t, { x, y, w, h: 0.3, fontFace: MONO, fontSize: 9, bold: true, color: real ? COL.orangeSoft : COL.sim, align: "center", valign: "middle", margin: 0, isTextBox: true });
  return w;
}

function body(s, text, o) { s.addText(text, { fontSize: 15, color: COL.muted, margin: 0, valign: "top", isTextBox: true, paraSpaceAfter: 6, ...o }); }
const run = (text, o = {}) => ({ text, options: o });

// =====================================================================================================================
// 01 BASIC INFORMATION
// =====================================================================================================================
{
  sceneNo++;
  pres.addSection({ title: "01 Basic Information" }); currentSection = "01 Basic Information";
  const s = pres.addSlide({ masterName: "Opening", sectionTitle: currentSection });
  s.addText("01 · BASIC INFORMATION", { x: M, y: 0.42, w: 6, h: 0.32, fontFace: MONO, fontSize: 11, color: COL.orange, bold: true, charSpacing: 2, margin: 0, isTextBox: true });
  s.addImage({ path: IMG("logo.png"), x: M, y: 1.0, w: 1.25, h: 1.25, altText: "PhoneNix logo: a phoenix drawn as orange nodes and links" });
  s.addText("PhoneNix", { x: M, y: 2.35, w: 6.6, h: 1.1, fontFace: THEME.headFontFace, fontSize: 66, color: COL.text, margin: 0, isTextBox: true });
  s.addText("Phones that rise together.", { x: M, y: 3.42, w: 6.6, h: 0.5, fontSize: 24, color: COL.orange, margin: 0, isTextBox: true });
  const rows = [["FULL NAME", "Archit Dandavate"], ["TRACK", "App Development"], ["PROJECT ID", "SNH-AD-04 · DeviceMesh"], ["PROJECT TITLE", "PhoneNix: nearby phones that become one cooperative computer"]];
  rows.forEach(([k, v], i) => {
    const y = 4.25 + i * 0.47;
    s.addText(k, { x: M, y, w: 1.75, h: 0.4, fontFace: MONO, fontSize: 10, color: COL.muted, valign: "middle", margin: 0, isTextBox: true });
    s.addText(v, { x: M + 1.8, y, w: 5.2, h: 0.4, fontSize: 15, bold: true, color: COL.text, valign: "middle", margin: 0, isTextBox: true });
  });
  // Three phones, linked: the cast of the story.
  const a = phone(s, { x: 9.55, y: 0.95, h: 2.1, color: COL.blue, label: "PIXEL 8" , screen: (x, y, w, h) => grid(s, x, y, w, h, COL.blue) });
  const b = phone(s, { x: 8.0, y: 3.55, h: 2.1, color: COL.green, label: "GALAXY M04", screen: (x, y, w, h) => grid(s, x, y, w, h, COL.green) });
  const c = phone(s, { x: 11.1, y: 3.55, h: 2.1, color: COL.pink, label: "GALAXY A31", screen: (x, y, w, h) => grid(s, x, y, w, h, COL.pink) });
  link(s, [a.cx, a.y + a.h], [b.cx, b.y]); link(s, [a.cx, a.y + a.h], [c.cx, c.y]); link(s, [b.x + b.w, b.cy], [c.x, c.cy]);
  caption(s, "This is the story of three ordinary phones that learned to work as one.");
  scrubber(s);
  s.addNotes("Hi, I'm Archit Dandavate. This is PhoneNix, my App Development entry for problem statement SNH-AD-04, DeviceMesh. It lets nearby Android phones join into one temporary computer. The three phones on the right are the real phones I built and measured it on: a Pixel 8, a Galaxy M04 and a Galaxy A31.");
}

// A screen full of tiles in one phone's colour (a slice of shared work).
function grid(s, x, y, w, h, color, n = 3, rows = 5) {
  const gap = 0.05, cw = (w - gap * (n - 1)) / n, ch = (h - gap * (rows - 1)) / rows;
  for (let r = 0; r < rows; r++) for (let c = 0; c < n; c++) {
    const on = (r * n + c) % 4 !== 3;
    s.addShape(pres.shapes.RECTANGLE, { x: x + c * (cw + gap), y: y + r * (ch + gap), w: cw, h: ch, fill: { color: on ? color : COL.highest, transparency: on ? 15 : 0 }, line: { type: "none" }, objectName: "Tile" });
  }
}

// =====================================================================================================================
// 02 PROBLEM & CONTEXT
// =====================================================================================================================
{
  const s = scene("Scene left", "02 Problem & Context", "02 · PROBLEM & CONTEXT · PROBLEM STATEMENT", "Every phone is a computer. Each works alone.");
  body(s, [
    run("Every phone carries a processor, camera, mic, sensors and radios. A few phones in one room add up to a small computer, but no app can use it: each phone only knows its own hardware.", { breakLine: true }),
    run("So heavy work either waits on one phone or goes to a cloud server, which needs internet, costs data and sends private data away. Where the network is weakest, neither works."),
  ], { x: M, y: 2.2, w: 6.2, h: 2.5, fontSize: 16, color: COL.text, paraSpaceAfter: 12 });
  badge(s, "real", M, 4.85, "REAL · 1 Dec · Pixel on wireless adb");
  body(s, [run("For example: ", { color: COL.muted }), run("22.1 s", { bold: true, color: COL.text }), run(" for our budget Galaxy M04 to render a benchmark image alone, while two faster phones beside it sat idle.")], { x: M, y: 5.25, w: 6.2, h: 0.7, fontSize: 13 });
  const idle = (x, y, w, h) => { s.addText("idle", { x, y: y + h / 2 - 0.2, w, h: 0.4, fontFace: MONO, fontSize: 12, color: COL.outline, align: "center", margin: 0, isTextBox: true }); };
  phone(s, { x: 7.45, y: 2.2, h: 2.6, color: COL.blue, label: "PIXEL 8", sub: "idle", screen: idle });
  phone(s, { x: 9.35, y: 1.85, h: 3.0, color: COL.green, label: "GALAXY M04", sub: "working alone", glow: true, screen: (x, y, w, h) => {
    grid(s, x, y, w, h * 0.72, COL.green, 3, 5);
    s.addText("22.1 s", { x, y: y + h * 0.78, w, h: 0.35, fontFace: MONO, fontSize: 14, bold: true, color: COL.text, align: "center", margin: 0, isTextBox: true });
  } });
  phone(s, { x: 11.25, y: 2.2, h: 2.6, color: COL.pink, label: "GALAXY A31", sub: "idle", screen: idle });
  caption(s, "The computing power is already in the room. Nothing connects it.");
  scrubber(s);
  s.addNotes("The problem. Every phone is a capable computer: a processor, camera, mic, sensors and radios. Put a few phones in one room and together they're a small cluster, but no app can use it, because each phone only knows its own hardware. So heavy work either waits on one phone, or goes to a cloud server, which needs internet, costs data and sends private data away. And where the network is weakest, neither option works. Here's what that looks like: our budget Galaxy M04 took 22.1 seconds to render a benchmark image on its own, while the two faster phones next to it sat idle.");
}
{
  const s = scene("Scene wide", null, "02 · PROBLEM & CONTEXT · USERS AND WHY IT MATTERS", "Who needs phones that pool, and why now");
  const users = [
    ["Relief and rescue teams", "No network after a disaster. Triage photos together, text an SOS through whichever phone still has a bar of signal.", COL.blue],
    ["Field survey and NGO teams", "Hours of recordings and hundreds of photos to process in a village with no data plan.", COL.green],
    ["Schools and colleges", "A drawer of old phones on chargers becomes a standing compute cluster for a lab.", COL.pink],
    ["Groups at events and on treks", "Chat, share files and play music in sync with no internet at all.", COL.amber],
  ];
  s.addText("TARGET USERS / STAKEHOLDERS", { x: M, y: 2.05, w: 6.4, h: 0.3, fontFace: MONO, fontSize: 10, color: COL.muted, margin: 0, isTextBox: true });
  users.forEach(([t, d, c], i) => {
    const y = 2.45 + i * 0.92;
    // three tiny linked phones in the user's colour: a mini mesh as the bullet
    for (let k = 0; k < 3; k++) s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x: M + k * 0.22, y: y + (k === 1 ? 0 : 0.12), w: 0.16, h: 0.3, fill: { color: COL.card }, line: { color: c, width: 1.5 }, rectRadius: 0.04 });
    s.addText(t, { x: M + 0.85, y, w: 5.6, h: 0.32, fontSize: 16, bold: true, color: COL.text, margin: 0, isTextBox: true });
    s.addText(d, { x: M + 0.85, y: y + 0.32, w: 5.6, h: 0.52, fontSize: 12.5, color: COL.muted, margin: 0, valign: "top", isTextBox: true });
  });
  // Why it matters: three "beats" on the right
  s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x: 7.55, y: 2.05, w: 5.18, h: 3.95, fill: { color: COL.card }, line: { type: "none" }, rectRadius: 0.12, objectName: "Why panel" });
  s.addText("WHY THIS PROBLEM MATTERS", { x: 7.85, y: 2.25, w: 4.6, h: 0.3, fontFace: MONO, fontSize: 10, color: COL.orange, margin: 0, isTextBox: true });
  const why = [
    ["Operational", "Work finishes faster on hardware people already carry. No server to rent, no data plan, no setup."],
    ["Resilient", "No single point of failure: if a phone or even the coordinating phone dies, the job still completes."],
    ["Private", "Data stays on the group's phones. Faces are blurred before a photo leaves its owner's phone."],
    ["Sustainable", "Old phones get a second life as helpers instead of e-waste."],
  ];
  why.forEach(([t, d], i) => {
    const y = 2.68 + i * 0.82;
    s.addText([run(t + "  ", { bold: true, color: COL.text }), run(d, { color: COL.muted })], { x: 7.85, y, w: 4.65, h: 0.75, fontSize: 13, margin: 0, valign: "top", isTextBox: true });
  });
  caption(s, "No tower, no server, no laptop. Just the phones people already carry.");
  scrubber(s);
  s.addNotes("Who is this for? Relief teams working without a network, survey teams with hours of recordings and no data plan, schools with drawers of old phones, and groups at events or on treks. Why it matters: work gets done faster on hardware that's already there, with no server; the group keeps working when a phone dies; data never leaves the group's phones; and old phones become useful again.");
}
{
  const s = scene("Scene wide", null, "02 · PROBLEM & CONTEXT · MAPPED HACKATHON CHALLENGE", "SNH-AD-04: seven things a mesh must prove");
  const items = [
    ["Multi-device discovery", "Nearby Connections over Bluetooth + Wi-Fi; join by QR or code; auto-rejoin"],
    ["Capability exchange", "Every heartbeat lists cores, battery and the task kinds the phone can run right now"],
    ["Workload distribution", "Earliest-finish scheduling using each phone's learned speed per task kind"],
    ["Distributed execution", "Split jobs, pipelines, surveys and signed WebAssembly plugins"],
    ["Device failure handling", "Adaptive heartbeats, tail copies, migration, and failover of the coordinator itself"],
    ["Result aggregation", "Results keyed by task id, so retries and copies never double-count"],
    ["Security controls", "AES-256-GCM per link from the pairing code, approval codes, trust controls"],
  ];
  // A zig-zag chain of nodes, like the logo's wing.
  const x0 = M + 0.85, x1 = W - M - 0.85, n = items.length;
  const pts = items.map((_, i) => [x0 + (i * (x1 - x0)) / (n - 1), i % 2 === 0 ? 3.1 : 3.9]);
  for (let i = 0; i < n - 1; i++) link(s, pts[i], pts[i + 1], { nodes: false });
  items.forEach(([t, d], i) => {
    const [cx, cy] = pts[i];
    s.addShape(pres.shapes.OVAL, { x: cx - 0.24, y: cy - 0.24, w: 0.48, h: 0.48, fill: { color: COL.orange }, line: { color: COL.bg, width: 2 }, objectName: `Output ${i + 1}` });
    s.addText("✓", { x: cx - 0.24, y: cy - 0.24, w: 0.48, h: 0.48, fontSize: 16, bold: true, color: COL.bg, align: "center", valign: "middle", margin: 0, isTextBox: true });
    const top = i % 2 === 0;
    const bw = 1.6;
    s.addText(t, { x: cx - bw / 2, y: top ? 2.3 : 4.3, w: bw, h: 0.55, fontSize: 13, bold: true, color: COL.text, align: "center", valign: top ? "bottom" : "top", margin: 0, isTextBox: true });
    s.addText(d, { x: cx - bw / 2, y: top ? 4.55 : 4.9, w: bw, h: 1.2, fontSize: 10.5, color: COL.muted, align: "center", valign: "top", margin: 0, isTextBox: true });
  });
  caption(s, "All seven expected outputs are in the app and covered by tests.");
  scrubber(s);
  s.addNotes("The challenge we mapped is SNH-AD-04, DeviceMesh. Its expected output is a prototype showing seven things: discovery, capability exchange, workload distribution, distributed execution, failure handling, result aggregation and security controls. Each of these is a real part of the app, and each has JVM tests against a simulated network.");
}

// =====================================================================================================================
// 03 SOLUTION OVERVIEW
// =====================================================================================================================
{
  const s = scene("Scene wide", "03 Solution Overview", "03 · SOLUTION OVERVIEW · WORKFLOW", "What if the phones could share one job?");
  // The life of a job as a loop around the mesh.
  const steps = [
    ["1", "Discover", "Phones find each other over Nearby and pair with a code"],
    ["2", "Exchange", "Each phone says what it can run and how fast"],
    ["3", "Split", "The coordinator cuts the job into tasks"],
    ["4", "Run", "Each task goes to the phone expected to finish it first"],
    ["5", "Watch", "Heartbeats spot a silent phone; its tasks move"],
    ["6", "Assemble", "Results come back and are joined in order"],
  ];
  const cx = 6.67, cy = 4.0, rx = 3.3, ry = 1.55;
  const P = steps.map((_, i) => { const a = -Math.PI / 2 + (i * 2 * Math.PI) / steps.length; return [cx + rx * Math.cos(a), cy + ry * Math.sin(a)]; });
  for (let i = 0; i < steps.length; i++) link(s, P[i], P[(i + 1) % steps.length], { nodes: false, color: COL.line, width: 1.5 });
  // centre: the coordinator with tasks fanning out
  const c = phone(s, { x: cx - 0.42, y: cy - 0.85, h: 1.7, color: COL.orange, screen: (x, y, w, h) => grid(s, x, y, w, h, COL.orange, 3, 4) });
  s.addText("COORDINATOR", { x: cx - 1, y: cy + 0.9, w: 2, h: 0.25, fontFace: MONO, fontSize: 9.5, color: COL.orange, bold: true, align: "center", margin: 0, isTextBox: true });
  steps.forEach(([n, t, d], i) => {
    const [x, y] = P[i];
    s.addShape(pres.shapes.OVAL, { x: x - 0.25, y: y - 0.25, w: 0.5, h: 0.5, fill: { color: COL.card }, line: { color: COL.orange, width: 2 }, objectName: `Step ${n}` });
    s.addText(n, { x: x - 0.25, y: y - 0.25, w: 0.5, h: 0.5, fontFace: MONO, fontSize: 14, bold: true, color: COL.orange, align: "center", valign: "middle", margin: 0, isTextBox: true });
    const left = x < cx - 0.5, right = x > cx + 0.5;
    const bw = 2.5;
    const bx = left ? x - 0.35 - bw : x + 0.35;
    s.addText([run(t, { bold: true, color: COL.text, fontSize: 14, breakLine: true }), run(d, { color: COL.muted, fontSize: 11 })],
      // the top and bottom labels sit clear of the links leaving their node
      { x: bx, y: i === 0 ? y - 0.8 : i === 3 ? y - 0.1 : y - 0.38, w: bw, h: 0.8, align: left ? "right" : "left", valign: "top", margin: 0, isTextBox: true });
  });
  caption(s, "Any phone can coordinate. If it dies, the next one in line takes over.");
  scrubber(s);
  s.addNotes("Here's the idea. Phones discover each other over Google Nearby Connections and pair with a code. Each one says what it can run and how fast it is. The coordinator splits a job into tasks and gives each task to the phone expected to finish it first. Heartbeats notice a phone that goes quiet, and its tasks move to a healthy phone. Results come back keyed by task, so nothing is counted twice, and they're joined in order. And if the coordinator itself dies, the next phone in line takes over.");
}
{
  const s = scene("Scene wide", null, "03 · SOLUTION OVERVIEW · ARCHITECTURE", "One app, two languages, one tested engine");
  const col = (x, w, title, sub, color, rows) => {
    s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x, y: 2.05, w, h: 3.95, fill: { color: COL.card }, line: { color: color, width: 1.5 }, rectRadius: 0.12, objectName: title });
    s.addText(title, { x: x + 0.25, y: 2.2, w: w - 0.5, h: 0.4, fontSize: 17, bold: true, color: COL.text, margin: 0, isTextBox: true });
    s.addText(sub, { x: x + 0.25, y: 2.58, w: w - 0.5, h: 0.3, fontFace: MONO, fontSize: 9.5, color, margin: 0, isTextBox: true });
    rows.forEach((r, i) => {
      s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x: x + 0.25, y: 3.0 + i * 0.58, w: w - 0.5, h: 0.48, fill: { color: COL.high }, line: { type: "none" }, rectRadius: 0.06 });
      s.addText(r, { x: x + 0.4, y: 3.0 + i * 0.58, w: w - 0.8, h: 0.48, fontSize: 11.5, color: COL.text, valign: "middle", margin: 0, isTextBox: true });
    });
  };
  col(M, 2.8, "Flutter UI", "app/lib · Dart", COL.blue, ["Onboarding + 4 tabs", "Feature screens as small apps", "Mesh bar on every screen", "Live task chart"]);
  col(4.35, 4.6, "Kotlin engine (Android side)", "app/android · Kotlin", COL.green, ["MeshEngine: the session", "MeshService: foreground service", "NearbyTransport: Nearby Connections", "Executors: ML Kit, Vosk, MediaCodec, SMS…", "Plugins: WebAssembly in a sandbox"]);
  col(9.9, 2.83, "mesh-core", "pure Kotlin/JVM · no Android", COL.orange, ["Coordinator + scheduler", "Failure detector, migration", "Security, multi-hop", "Failover, aggregation"]);
  // bridges between columns
  const bridge = (x, label) => {
    link(s, [x - 0.4, 4.1], [x + 0.4, 4.1]);
    s.addText(label, { x: x - 0.47, y: 4.22, w: 0.94, h: 0.6, fontFace: MONO, fontSize: 7.5, color: COL.muted, align: "center", margin: 0, isTextBox: true });
  };
  bridge(3.875, "Method-\nChannel +\nEventChannel");
  bridge(9.425, "composite\nGradle\nbuild");
  caption(s, "The mesh logic has no Android in it, so 159 tests run it on a fake network.");
  scrubber(s);
  s.addNotes("The architecture. All UI is Flutter. All mesh logic is Kotlin. The bottom layer, mesh-core, is pure Kotlin with no Android imports: the coordinator, scheduler, failure detector, migration, security, multi-hop and failover. Because it has no Android in it, 159 tests run it on a fake network in virtual time. The Android side wraps it: Nearby Connections for the radio, a foreground service so the mesh survives the screen turning off, and executors for the actual work. Flutter talks to the engine through one MethodChannel for commands and an EventChannel for state, twice a second.");
}

// =====================================================================================================================
// 04 APP DEVELOPMENT
// =====================================================================================================================
{
  const s = scene("Scene left", "04 App Development", "04 · APP DEVELOPMENT · MOBILE APPLICATION ARCHITECTURE", "Open the app: the mesh is always on screen");
  const shot = screenshot(s, "mesh_tab.jpg", { x: 9.15, y: 0.6, h: 5.35 });
  const notes = [
    ["Onboarding", "Three steps: permissions, radios, a name. Permissions are asked when a feature needs them."],
    ["Four tabs", "Home (feature apps), Mesh (who's in, how far), Activity (every event), Settings."],
    ["The live mesh", "Phones in their colours, how many tasks each has done, encrypted and offline badges."],
    ["Runs in the background", "A foreground service keeps the mesh alive with the screen off."],
    ["Simulator mode", "Three virtual phones on one device, always labelled SIMULATED."],
  ];
  notes.forEach(([t, d], i) => {
    const y = 2.15 + i * 0.78;
    s.addShape(pres.shapes.OVAL, { x: M, y: y + 0.06, w: 0.16, h: 0.16, fill: { color: COL.orange }, line: { type: "none" } });
    s.addText([run(t, { bold: true, color: COL.text, breakLine: true }), run(d, { color: COL.muted, fontSize: 12.5 })], { x: M + 0.35, y, w: 7.0, h: 0.75, fontSize: 15, margin: 0, valign: "top", isTextBox: true });
  });
  // a link from the list to the phone's mesh graph
  link(s, [7.75, 3.55], [shot.x + 0.7, 2.6]);
  s.addText("Screenshot: in-app simulator (env=sim)", { x: shot.x - 0.3, y: 6.02, w: shot.w + 0.6, h: 0.22, fontFace: MONO, fontSize: 8, color: COL.outline, align: "center", margin: 0, isTextBox: true });
  caption(s, "Every phone runs the same app. Any of them can start or coordinate.");
  scrubber(s);
  s.addNotes("The mobile app. A three-step onboarding sets up permissions, Bluetooth and Wi-Fi and a phone name, and permissions are only asked when a feature needs them. Four tabs: Home with the feature apps, Mesh with the live graph of phones, Activity with every event, and Settings. A foreground service keeps the mesh alive when the screen is off. And a simulator mode runs three virtual phones on one device so anyone can try it, always clearly labelled as simulated.");
}
{
  const s = scene("Scene wide", null, "04 · APP DEVELOPMENT · APP → BACKEND/API → DATABASE WORKFLOW", "No server: the coordinating phone is the backend");
  const stage = (x, w, kicker, title, color, lines) => {
    s.addText(kicker, { x, y: 2.05, w, h: 0.3, fontFace: MONO, fontSize: 10, color, bold: true, margin: 0, isTextBox: true });
    s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x, y: 2.4, w, h: 3.1, fill: { color: COL.card }, line: { color, width: 1.5 }, rectRadius: 0.12, objectName: kicker });
    s.addText(title, { x: x + 0.25, y: 2.55, w: w - 0.5, h: 0.45, fontSize: 17, bold: true, color: COL.text, margin: 0, isTextBox: true });
    s.addText(lines.map((l, i) => run(l, { bullet: true, breakLine: i < lines.length - 1 })), { x: x + 0.25, y: 3.1, w: w - 0.45, h: 2.7, fontSize: 12.5, color: COL.muted, margin: 0, valign: "top", paraSpaceAfter: 7, isTextBox: true });
  };
  stage(M, 3.6, "APP", "Any phone's screen", COL.blue, ["You pick photos, a video or a recording", "Tap Run: one MethodChannel call", "State streams back twice a second; every finished task arrives as an event"]);
  stage(4.87, 3.6, "BACKEND / API", "The coordinator phone", COL.orange, ["Splits the job, schedules each task, watches heartbeats", "API = typed messages over Nearby links, AES-256-GCM per link, replay-protected", "Workers run tasks and send results back"]);
  stage(9.14, 3.6, "DATABASE", "Memory + app-private files", COL.green, ["Phone registry and task table live in memory", "Results keyed by task id: a retry can't double-count", "Workers delete inputs and results when the job ends", "Saved group code: app-private storage only"]);
  link(s, [M + 3.6 + 0.04, 4.15], [4.87 - 0.04, 4.15]);
  link(s, [4.87 + 3.6 + 0.04, 4.15], [9.14 - 0.04, 4.15]);
  caption(s, "Offline by design: nothing leaves the group's phones.");
  scrubber(s);
  s.addNotes("The format asks for the App, Backend/API, Database workflow. PhoneNix has no server on purpose. The app is the Flutter screen on whichever phone starts the job: one call into the engine, then state and task events stream back. The backend is the coordinating phone: it splits the job, schedules every task and watches heartbeats. The API is typed messages over Nearby links, each link encrypted with its own AES-GCM key from the pairing code. The database is memory: the phone registry and task table. Results are keyed by task, so a retried task can't be counted twice, and workers delete inputs and results when the job ends.");
}
{
  const s = scene("Scene wide", null, "04 · APP DEVELOPMENT · KEY MOBILE FUNCTIONALITIES", "Every feature is a small app");
  const shots = [
    ["fractal.jpg", "Mesh fractal", "Each tile outlined in its phone's colour"],
    ["transcribe.jpg", "Transcribe", "Long recordings to timestamped text, offline"],
    ["shrink.jpg", "Photo shrink", "Batches shrunk across phones, location removed"],
    ["relay.jpg", "Relay", "SOS by SMS via any phone with signal"],
    ["chat.jpg", "Group chat", "Messages, files and voice notes, no internet", 432 / 898],
    ["docscan_pdf.jpg", "Doc scanner", "Pages to a searchable PDF, one page per phone", 432 / 898],
  ];
  const h = 3.05, gap = 0.36;
  const w0 = h * (720 / 1496);
  const totalW = shots.length * w0 + (shots.length - 1) * gap;
  let x = (W - totalW) / 2;
  shots.forEach(([f, t, d, r]) => {
    screenshot(s, f, { x, y: 2.15, h, ratio: r || 720 / 1496, label: t });
    s.addText(t, { x: x - 0.15, y: 5.3, w: w0 + 0.3, h: 0.28, fontSize: 13, bold: true, color: COL.text, align: "center", margin: 0, isTextBox: true });
    s.addText(d, { x: x - 0.1, y: 5.56, w: w0 + 0.2, h: 0.62, fontSize: 10, color: COL.muted, align: "center", valign: "top", margin: 0, isTextBox: true });
    x += w0 + gap;
  });
  s.addText("Mesh bar on every screen: who did the work · also photo triage, sensing, shared internet, speakers, plugins, trust · screenshots: simulator (env=sim)", { x: M, y: 1.68, w: 12.1, h: 0.3, fontSize: 10.5, color: COL.muted, margin: 0, isTextBox: true });
  caption(s, "Each screen works on its own, with its result and its mesh stats together.");
  scrubber(s);
  s.addNotes("Here are some of the feature apps. The mesh fractal outlines every tile in the colour of the phone that drew it. Transcribe turns long recordings into timestamped text, shared out across phones, fully offline. Photo shrink compresses a batch of photos and strips their location. Relay sends a check-in or SOS by real SMS through any phone that still has signal. Group chat carries messages, files and voice notes with no internet. And the document scanner turns photographed pages into a searchable PDF, one page per phone. Every screen has the same mesh bar at the top showing which phone did how much.");
}
{
  const s = scene("Scene left", "05 Impact & Demo Summary", "05 · IMPACT & DEMO SUMMARY · EXPECTED IMPACT", "Computing that goes where the cloud can't");
  const impacts = [
    ["Computing without infrastructure", "Heavy work like on-device AI, speech and video runs where there is no cloud, no tower and no data plan.", COL.blue],
    ["Every phone gets the group's speed", "A budget phone can finish work it could never do in time alone, by borrowing the phones around it.", COL.green],
    ["Privacy by staying local", "Data is processed on the group's own phones instead of being uploaded to someone else's server.", COL.pink],
    ["A second life for old phones", "Phones in drawers become helpers: cheaper computing for schools and NGOs, and less e-waste.", COL.amber],
    ["A building block, not one app", "Any job that can be split into pieces can run on the mesh. Our feature apps are the first examples.", COL.orange],
  ];
  impacts.forEach(([h, d, c], i) => {
    const y = 2.15 + i * 0.8;
    s.addShape(pres.shapes.OVAL, { x: M, y: y + 0.08, w: 0.16, h: 0.16, fill: { color: c }, line: { type: "none" }, objectName: "Impact node" });
    if (i < impacts.length - 1) s.addShape(pres.shapes.LINE, { x: M + 0.08, y: y + 0.26, w: 0, h: 0.62, line: { color: COL.line, width: 1.5 }, objectName: "Impact link" });
    s.addText([run(h, { bold: true, color: COL.text, fontSize: 15.5, breakLine: true }), run(d, { color: COL.muted, fontSize: 12 })], { x: M + 0.4, y, w: 6.9, h: 0.78, margin: 0, valign: "top", isTextBox: true });
  });
  // Proof it works: the measured results, kept as evidence for the claims on the left.
  s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x: 8.15, y: 2.05, w: 4.58, h: 3.95, fill: { color: COL.card }, line: { type: "none" }, rectRadius: 0.12, objectName: "Proof panel" });
  s.addText("PROOF IT WORKS", { x: 8.4, y: 2.22, w: 4.1, h: 0.3, fontFace: MONO, fontSize: 10, bold: true, color: COL.orange, margin: 0, isTextBox: true });
  badge(s, "real", 8.4, 2.58, "REAL · 3 phones · Pixel 8 on wireless adb");
  const proof = [
    ["1.92×", "faster photo analysis than the Pixel 8 alone"],
    ["3.5×", "faster than the budget M04 alone"],
    ["< 7 s", "to recover after losing the coordinating phone"],
  ];
  proof.forEach(([big, d], i) => {
    const y = 3.08 + i * 0.95;
    s.addText(big, { x: 8.4, y, w: 1.55, h: 0.8, fontFace: THEME.headFontFace, fontSize: 32, color: COL.orange, margin: 0, valign: "middle", isTextBox: true });
    s.addText(d, { x: 10.0, y, w: 2.55, h: 0.8, fontSize: 12.5, color: COL.text, margin: 0, valign: "middle", isTextBox: true });
  });
  caption(s, "Not every job wins: tiny tasks lost 3× to the radio. We show that too.");
  scrubber(s);
  s.addNotes("The expected impact is about the technology, not just our apps. When nearby phones can pool, computing goes where the cloud can't. Heavy work like on-device AI, speech and video can run with no tower, no server and no data plan. Every phone gets the group's speed, so a budget phone can finish work it could never do in time alone. Data stays on the group's own phones instead of being uploaded. Old phones in drawers become useful helpers, which means cheaper computing for schools and NGOs and less e-waste. And it's a building block: any job that can be split into pieces can run on the mesh; our feature apps are the first examples. The proof that it works, measured on three real phones: photo analysis 1.92 times faster than the Pixel alone, 3.5 times faster than the budget M04 alone, and recovery in under seven seconds when the coordinating phone was taken away. And honestly, not every job wins: very light tasks were about three times slower, because the radio costs more than the computation. The app shows a this-phone-only comparison so users can see that for themselves.");
}
{
  const s = scene("Scene left", null, "05 · IMPACT & DEMO SUMMARY · SCALE", "Add phones: heavy work keeps scaling");
  badge(s, "sim", M, 2.05, "SIMULATED · env=fake");
  body(s, [
    run("Heavy computing keeps scaling: ", { color: COL.text, bold: true }), run("14.8× faster with 16 phones.", { breakLine: true }),
    run("Data-heavy work stops near 4 phones: ", { color: COL.text, bold: true }), run("every input goes out through one radio.", { breakLine: true }),
    run("Losing 2 of 8 phones mid-job ", { color: COL.text, bold: true }), run("still gives the right answer, a little later."),
  ], { x: M, y: 2.6, w: 6.5, h: 3.3, fontSize: 15, paraSpaceAfter: 14 });
  s.addChart(pres.charts.LINE, [
    { name: "Compute-heavy", labels: ["1", "2", "4", "8", "12", "16"], values: [1, 1.99, 3.94, 7.7, 11.28, 14.83] },
    { name: "Data-heavy", labels: ["1", "2", "4", "8", "12", "16"], values: [1, 1.63, 1.97, 1.84, 1.71, 1.61] },
  ], {
    x: 7.45, y: 1.95, w: 5.3, h: 4.1,
    chartColors: [COL.orange, COL.pink], lineSize: 2.5, lineDataSymbol: "circle", lineDataSymbolSize: 7,
    showTitle: true, title: "Speed-up vs phones in the mesh", titleColor: COL.text, titleFontSize: 12, titleFontFace: "+mn-lt",
    showLegend: true, legendPos: "b", legendColor: COL.muted, legendFontSize: 10, legendFontFace: "+mn-lt",
    catAxisLabelColor: COL.muted, valAxisLabelColor: COL.muted, catAxisLabelFontSize: 10, valAxisLabelFontSize: 10,
    catAxisLabelFontFace: "+mn-lt", valAxisLabelFontFace: "+mn-lt",
    showCatAxisTitle: true, catAxisTitle: "phones", catAxisTitleColor: COL.muted, catAxisTitleFontSize: 10,
    valGridLine: { color: COL.line, size: 0.75 }, catGridLine: { style: "none" },
    catAxisLineColor: COL.line, valAxisLineShow: false, valAxisMaxVal: 16, valAxisMajorUnit: 4,
    plotArea: { fill: { color: COL.card } }, chartArea: { fill: { color: COL.card }, roundedCorners: false },
  });
  caption(s, "Long recordings and video are compute-heavy: the jobs where pooling pays.");
  scrubber(s);
  s.addNotes("How far does it scale? Real phones stop at three, so this is the simulator, clearly labelled: the same engine on a fake network with realistic radio speed. Compute-heavy work scales almost linearly, 14.8 times on 16 phones. Data-heavy work peaks around four phones, because every task's input leaves through the coordinator's one radio. That's why the newest jobs, transcription and video re-encoding, are the compute-heavy kind. And losing two of eight phones mid-job still gives the right answer, just 26 percent later.");
}
{
  const s = scene("Scene left", null, "05 · IMPACT & DEMO SUMMARY · KEY DIFFERENTIATORS", "What makes PhoneNix different");
  const items = [
    ["The coordinator can die too", "A line of succession: the next phone takes over and finished results are handed on, so nothing is computed twice."],
    ["Every decision explains itself", "Tap any task: \"Why this phone?\" shows each phone's estimated finish time when the scheduler chose."],
    ["New abilities travel phone to phone", "Signed WebAssembly plugins, installed only with consent, run sandboxed, advertised as new capabilities."],
    ["One bar of signal is enough", "Relay sends a group's SOS as a real SMS from whichever phone has signal, and hands over if it drops."],
    ["The owner stays in charge", "Battery floor, charging-only, CPU cap, a camera/mic in-use bar, and a log of everything that ran."],
  ];
  items.forEach(([t, d], i) => {
    const y = 2.1 + i * 0.8;
    s.addText(String(i + 1).padStart(2, "0"), { x: M, y, w: 0.6, h: 0.4, fontFace: MONO, fontSize: 15, bold: true, color: COL.orange, margin: 0, isTextBox: true });
    s.addText([run(t, { bold: true, color: COL.text, fontSize: 15, breakLine: true }), run(d, { color: COL.muted, fontSize: 11.5 })], { x: M + 0.65, y, w: 6.75, h: 0.78, margin: 0, valign: "top", isTextBox: true });
  });
  screenshot(s, "why.jpg", { x: 9.3, y: 0.6, h: 5.35, label: "Why this phone? sheet" });
  s.addText("Screenshot: in-app simulator (env=sim)", { x: 9.0, y: 6.02, w: 3.2, h: 0.22, fontFace: MONO, fontSize: 8, color: COL.outline, align: "center", margin: 0, isTextBox: true });
  caption(s, "Also built and tested in simulation: extended range over several hops.");
  scrubber(s);
  s.addNotes("What's different. First, the coordinator itself can fail: phones keep a line of succession, the next one takes over and finished results are handed on. Second, the scheduler explains itself: tap any task and see why that phone got it. Third, new abilities travel phone to phone as signed WebAssembly plugins that run in a sandbox. Fourth, one bar of signal is enough: Relay sends the group's SOS by SMS from whichever phone has signal. Fifth, the owner of each phone stays in charge with trust controls. Extended range, where phones reach the group through other phones, is implemented and tested in simulation.");
}
{
  const s = scene("Scene wide", null, "05 · IMPACT & DEMO SUMMARY · DEMO FLOW", "The demo in five shots, and what to notice");
  const shots = [
    ["Join", "Scan the QR. Both phones show the same 4-digit code; approve.", "Pairing code → per-link encryption"],
    ["Share one job", "Render the fractal. Tiles appear in three phone colours.", "Faster phones get more tiles"],
    ["Kill the coordinator", "Take the Pixel away mid-session.", "Another phone takes over, the job finishes"],
    ["Heavy real work", "Transcribe a long recording; pieces arrive coloured by phone.", "Text in order, with timestamps"],
    ["Compare honestly", "Run it again on this phone only.", "The mesh vs one phone, side by side"],
  ];
  const fw = 2.22, gap = 0.25, x0 = (W - (shots.length * fw + (shots.length - 1) * gap)) / 2;
  shots.forEach(([t, d, n], i) => {
    const x = x0 + i * (fw + gap), y = 2.1;
    // a storyboard frame
    s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x, y, w: fw, h: 1.85, fill: { color: COL.black }, line: { color: COL.highest, width: 1.25 }, rectRadius: 0.08, objectName: `Shot ${i + 1}` });
    s.addText(`SHOT ${i + 1}`, { x: x + 0.12, y: y + 0.08, w: 1.2, h: 0.22, fontFace: MONO, fontSize: 8.5, color: COL.outline, margin: 0, isTextBox: true });
    storyArt(s, i, x, y, fw);
    s.addText(t, { x, y: y + 2.0, w: fw, h: 0.32, fontSize: 14, bold: true, color: COL.text, margin: 0, isTextBox: true });
    s.addText(d, { x, y: y + 2.33, w: fw, h: 0.8, fontSize: 11, color: COL.muted, margin: 0, valign: "top", isTextBox: true });
    s.addText([run("NOTICE  ", { fontFace: MONO, fontSize: 8.5, bold: true, color: COL.orange }), run(n, { fontSize: 11, color: COL.text })], { x, y: y + 3.2, w: fw, h: 0.75, margin: 0, valign: "top", isTextBox: true });
  });
  caption(s, "Every number on screen in the demo is measured, or labelled SIMULATED.");
  scrubber(s);
  s.addNotes("The demo follows five shots. One: a phone joins by QR and both screens show the same four-digit code before the coordinator approves it. Two: one job shared, with fractal tiles appearing in three phone colours, more on the faster phone. Three: the money shot, the coordinating phone is taken away and another phone takes over. Four: heavy real work, a long recording transcribed with pieces coloured by phone. Five: the honest comparison, the same job on one phone only.");
}
// Small drawings inside the storyboard frames, from the same vocabulary.
function storyArt(s, i, x, y, fw) {
  const mid = y + 1.0;
  const mini = (px, py, c, o = {}) => s.addShape(pres.shapes.ROUNDED_RECTANGLE, { x: px, y: py, w: 0.32, h: 0.6, fill: { color: o.fill || COL.card }, line: { color: c, width: 1.5, dashType: o.dash }, rectRadius: 0.05 });
  if (i === 0) {
    mini(x + 0.55, mid - 0.3, COL.blue); mini(x + 1.35, mid - 0.3, COL.green);
    link(s, [x + 0.87, mid], [x + 1.35, mid]);
    s.addText("4 8 2 7", { x: x + 0.2, y: y + 1.42, w: fw - 0.4, h: 0.26, fontFace: MONO, fontSize: 11, bold: true, color: COL.orange, align: "center", margin: 0, isTextBox: true });
  } else if (i === 1) {
    const cols = [COL.blue, COL.blue, COL.green, COL.pink, COL.blue, COL.green, COL.blue, COL.pink, COL.blue, COL.green, COL.blue, COL.blue];
    cols.forEach((c, k) => s.addShape(pres.shapes.RECTANGLE, { x: x + 0.55 + (k % 4) * 0.29, y: y + 0.55 + Math.floor(k / 4) * 0.29, w: 0.25, h: 0.25, fill: { color: c }, line: { type: "none" } }));
  } else if (i === 2) {
    mini(x + 0.45, mid - 0.3, COL.blue, { dash: "dash" });
    s.addText("✕", { x: x + 0.45, y: mid - 0.3, w: 0.32, h: 0.6, fontSize: 18, bold: true, color: COL.red, align: "center", valign: "middle", margin: 0, isTextBox: true });
    mini(x + 1.4, mid - 0.3, COL.pink, { fill: COL.orangeDim });
    link(s, [x + 0.85, mid], [x + 1.36, mid], { dash: "dash", nodes: false });
    s.addText("takes over", { x: x + 1.05, y: y + 1.42, w: 1.1, h: 0.22, fontFace: MONO, fontSize: 8, color: COL.orangeSoft, align: "center", margin: 0, isTextBox: true });
  } else if (i === 3) {
    const segs = [COL.blue, COL.green, COL.pink, COL.blue, COL.green];
    segs.forEach((c, k) => s.addShape(pres.shapes.RECTANGLE, { x: x + 0.3 + k * 0.33, y: mid - 0.05, w: 0.3, h: 0.1, fill: { color: c }, line: { type: "none" } }));
    for (let k = 0; k < 22; k++) { const hh = 0.08 + 0.32 * Math.abs(Math.sin(k * 1.7)); s.addShape(pres.shapes.RECTANGLE, { x: x + 0.3 + k * 0.074, y: mid - 0.2 - hh, w: 0.04, h: hh, fill: { color: COL.outline }, line: { type: "none" } }); }
  } else {
    mini(x + 0.5, mid - 0.3, COL.blue); s.addText("1", { x: x + 0.5, y: mid - 0.3, w: 0.32, h: 0.6, fontFace: MONO, fontSize: 12, color: COL.muted, align: "center", valign: "middle", margin: 0, isTextBox: true });
    s.addText("vs", { x: x + 0.9, y: mid - 0.15, w: 0.4, h: 0.3, fontSize: 11, color: COL.muted, align: "center", margin: 0, isTextBox: true });
    [0, 1, 2].forEach((k) => mini(x + 1.32 + k * 0.2, mid - 0.3 + (k % 2) * 0.08, [COL.blue, COL.green, COL.pink][k]));
  }
}

// =====================================================================================================================
// TRACK CHECKLIST: APP DEVELOPMENT
// =====================================================================================================================
{
  const s = scene("Scene wide", "Track checklist: App Development", "TRACK CHECKLIST · APP DEVELOPMENT", "App Development checklist");
  const rows = [
    ["Platform", "Android (min SDK 26, Android 8.0+). Tested on Android 12, 14 and 17"],
    ["Framework", "Flutter 3.44 / Dart 3.12 for UI; native Kotlin 2.4 engine on the Android side"],
    ["Backend & APIs", "No server: the coordinating phone is the backend. Google Nearby Connections 19.5, ML Kit, Vosk, SmsManager, MediaCodec"],
    ["Database", "In-memory phone registry and task table; app-private files; results deleted when a job ends"],
    ["Authentication", "Pairing code → AES-256-GCM key per link, replay window, 4-digit approval code on both screens, remove/ban, signed plugins"],
    ["Device capabilities / APIs", "Bluetooth + Wi-Fi radios, camera (CameraX), mic, light and motion sensors, battery and thermal, SMS, location, hardware video encoder"],
    ["Architecture", "Flutter UI ⇄ MethodChannel/EventChannel ⇄ Kotlin engine + foreground service ⇄ mesh-core (pure Kotlin, 159 JVM tests)"],
    ["Deployment / build", "flutter build apk --release --split-per-abi (about 150 MB per CPU type, speech models bundled); Gradle composite build"],
  ];
  const tbl = rows.map(([k, v], i) => [
    { text: k, options: { bold: true, color: COL.text, fill: { color: i % 2 ? COL.card : COL.low }, fontSize: 12.5 } },
    { text: v, options: { color: COL.muted, fill: { color: i % 2 ? COL.card : COL.low }, fontSize: 12 } },
  ]);
  s.addTable(tbl, { x: M, y: 1.75, w: 12.13, colW: [2.75, 9.38], rowH: 0.52, border: { type: "solid", color: COL.bg, pt: 2 }, valign: "middle", margin: [0, 0.15, 0, 0.15], fontFace: THEME.bodyFontFace });
  caption(s, "Full details in the README and docs/AI_DISCLOSURE.md.");
  scrubber(s);
  s.addNotes("The App Development checklist. Android only, from Android 8, tested on Android 12, 14 and 17. Flutter for the UI with a native Kotlin engine. No server: the coordinating phone is the backend, using Nearby Connections, ML Kit, Vosk, SMS and MediaCodec. The database is in memory. Authentication is the pairing code, which gives every link its own AES-GCM key, plus an approval code shown on both screens. The app uses the radios, camera, mic, sensors, battery and thermal state, SMS, location and the hardware video encoder. Built with Flutter's release build, split per CPU type.");
}
{
  sceneNo++;
  const s = pres.addSlide({ masterName: "Opening", sectionTitle: currentSection });
  s.addImage({ path: IMG("logo.png"), x: (W - 1.4) / 2, y: 0.85, w: 1.4, h: 1.4, altText: "PhoneNix logo" });
  s.addText("Every phone in the room. One computer.", { x: M, y: 2.5, w: W - 2 * M, h: 0.9, fontFace: THEME.headFontFace, fontSize: 38, color: COL.text, align: "center", margin: 0, isTextBox: true });
  s.addText("PhoneNix · SNH-AD-04 DeviceMesh · Archit Dandavate", { x: M, y: 3.4, w: W - 2 * M, h: 0.4, fontSize: 16, color: COL.orange, align: "center", margin: 0, isTextBox: true });
  const facts = [["CODE", "github.com/theseriouscoder123/snh"], ["TESTS", "159 engine (JVM) + 76 Dart, all passing"], ["EVIDENCE", "docs/spikes/RESULTS.md: every number, real or simulated"], ["DISCLOSURE", "docs/AI_DISCLOSURE.md: libraries, models, AI assistance"]];
  facts.forEach(([k, v], i) => {
    const y = 4.15 + i * 0.42;
    s.addText(k, { x: 3.3, y, w: 1.6, h: 0.34, fontFace: MONO, fontSize: 10, color: COL.muted, align: "right", valign: "middle", margin: 0, isTextBox: true });
    s.addText(v, { x: 5.1, y, w: 5.6, h: 0.34, fontSize: 14, color: COL.text, valign: "middle", margin: 0, isTextBox: true, ...(i === 0 ? { hyperlink: { url: "https://github.com/theseriouscoder123/snh" } } : {}) });
  });
  caption(s, "Thank you. Questions are welcome.");
  scrubber(s);
  s.addNotes("That's PhoneNix: every phone in the room, one computer. The code, the tests, every measured number and the full disclosure of libraries, models and AI assistance are in the repository. Thank you.");
}

(async () => {
  const out = path.join(__dirname, "PhoneNix_SNH-AD-04.pptx");
  await pres.writeFile({ fileName: out });
  await applyTheme(out, THEME);
  console.log("wrote", out, "scenes", sceneNo);
})();
