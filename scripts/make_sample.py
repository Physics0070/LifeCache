"""Generates the original synthetic sample day (2026-11-26). Run: python -I scripts/make_sample.py
Everything here is invented. These are INPUT files only; no expected answers are stored."""
import math, os, random
from datetime import datetime, timedelta
from PIL import Image, ImageDraw, ImageFont

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "sample")
os.makedirs(OUT, exist_ok=True)
random.seed(26)
HOME, GATE, HALL, CAFE = (18.5000, 73.8000), (18.5175, 73.8465), (18.5200, 73.8500), (18.5226, 73.8524)
LIB = (18.5172, 73.8531)


def write(name, text):
    with open(os.path.join(OUT, name), "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def font(size):
    for n in ("arialbd.ttf", "DejaVuSans-Bold.ttf"):
        try:
            return ImageFont.truetype(n, size)
        except OSError:
            pass
    return ImageFont.load_default(size)


def dms(v):
    v = abs(v)
    d = int(v); m = int((v - d) * 60); s = round((v - d - m / 60) * 3600, 2)
    return (float(d), float(m), float(s))


def image(name, lines, when=None, geo=None, bg="#31424f", fg="#ffffff", camera="SampleCam", size=(1200, 900)):
    im = Image.new("RGB", size, bg)
    d = ImageDraw.Draw(im)
    w, h = size
    d.rectangle((0, int(h * .72), w, h), fill="#5b4636")
    d.rounded_rectangle((90, 150, w - 90, 150 + 150 * len(lines) + 50), 24, fill="#16202a", outline="#d8d2c4", width=6)
    for i, t in enumerate(lines):
        d.text((150, 190 + 150 * i), t, font=font(72), fill=fg)
    ex = Image.Exif()
    if when:
        ex[0x010F] = camera
        ex[0x0110] = camera
        sub = ex.get_ifd(0x8769)
        sub[0x9003] = when.strftime("%Y:%m:%d %H:%M:%S")
    if geo:
        g = ex.get_ifd(0x8825)
        g[1], g[2], g[3], g[4] = "N", dms(geo[0]), "E", dms(geo[1])
    im.save(os.path.join(OUT, name), exif=ex, quality=88)


def D(h, m):
    return datetime(2026, 11, 26, h, m)


# --- location track (IST = UTC+5:30). Recording stops 11:32 to 13:20: an intentional gap. ---
pts = []
def stay(p, a, b):
    t = a
    while t <= b:
        pts.append((t, p[0] + random.uniform(-6e-5, 6e-5), p[1] + random.uniform(-6e-5, 6e-5)))
        t += timedelta(minutes=2)
def move(p, q, a, b):
    n = int((b - a).total_seconds() // 60)
    for i in range(1, n):
        f = i / n
        pts.append((a + timedelta(minutes=i), p[0] + f * (q[0] - p[0]), p[1] + f * (q[1] - p[1])))
stay(HOME, D(8, 20), D(8, 44)); move(HOME, GATE, D(8, 44), D(9, 12)); stay(GATE, D(9, 12), D(9, 30))
move(GATE, HALL, D(9, 30), D(9, 36)); stay(HALL, D(9, 36), D(9, 40))  # no GPS indoors until 11:14
move(HALL, CAFE, D(11, 16), D(11, 22)); stay(CAFE, D(11, 22), D(11, 32))
stay(HALL, D(13, 20), D(14, 10)); move(HALL, LIB, D(14, 10), D(14, 18)); stay(LIB, D(14, 18), D(16, 30))
move(LIB, HOME, D(16, 30), D(17, 5)); stay(HOME, D(17, 5), D(19, 30))
trk = "".join(f'<trkpt lat="{a:.6f}" lon="{b:.6f}"><time>{(t - timedelta(hours=5, minutes=30)).strftime("%Y-%m-%dT%H:%M:%SZ")}</time></trkpt>\n' for t, a, b in pts)
wp = "".join(f'<wpt lat="{p[0]}" lon="{p[1]}"><name>{n}</name></wpt>\n' for n, p in
             (("Home", HOME), ("Campus Gate", GATE), ("Main Auditorium", HALL), ("Campus Cafe", CAFE), ("Library", LIB)))
write("morning.gpx", f'<?xml version="1.0"?>\n<gpx version="1.1" creator="LifeCache sample">\n{wp}<trk><trkseg>\n{trk}</trkseg></trk></gpx>\n')

write("calendar.ics", """BEGIN:VCALENDAR
VERSION:2.0
BEGIN:VEVENT
SUMMARY:Capstone Presentation
DTSTART;TZID=Asia/Kolkata:20261126T100000
DTEND;TZID=Asia/Kolkata:20261126T110000
LOCATION:Room 204
END:VEVENT
BEGIN:VEVENT
SUMMARY:Robotics Club Meeting
DTSTART;TZID=Asia/Kolkata:20261126T150000
DTEND;TZID=Asia/Kolkata:20261126T160000
LOCATION:Lab 3
STATUS:CANCELLED
END:VEVENT
BEGIN:VEVENT
SUMMARY:Dentist
DTSTART;TZID=Asia/Kolkata:20261126T180000
DTEND;TZID=Asia/Kolkata:20261126T183000
LOCATION:City Clinic
END:VEVENT
END:VCALENDAR
""")
write("project-group.txt", """26/11/2026, 08:05 - Asha: Capstone Presentation moved to Main Auditorium
26/11/2026, 08:07 - Ravi: Capstone Presentation starts at 10:15 I think
26/11/2026, 08:10 - Me: Okay leaving home soon
26/11/2026, 09:33 - Me: Reached campus, I am near Main Auditorium
26/11/2026, 09:50 - Prof Rao: Notice board says Capstone Presentation cancelled
26/11/2026, 10:45 - Asha: Sharing the final capstone report with the panel
26/11/2026, 11:24 - Me: We are at Campus Cafe, capstone done
26/11/2026, 14:40 - Ravi: Robotics Club Meeting is cancelled today
26/11/2026, 19:10 - Maa: Dinner at eight
""")
write("phone.apps.csv", """time,app
2026-11-26T08:15:00,Weather
2026-11-26T09:40:00,Slides Capstone Presentation
2026-11-26T09:58:00,Slides Capstone Presentation
2026-11-26T11:26:00,Payments
2026-11-26T13:25:00,Music
2026-11-26T14:42:00,Notes Robotics
""")
write("voice-1003.transcript.txt", """Recorded: 2026-11-26T10:03:00
Duration-Seconds: 95
We are in the Main Auditorium and the Capstone Presentation is starting. Panel of three.
""")
write("voice-1108.transcript.txt", """Recorded: 2026-11-26T11:08:00
Duration-Seconds: 40
Capstone Presentation finished. Questions were about evidence and privacy.
""")
write("speaker-notes.md", "Date: 2026-11-26T08:30:00\n# Capstone Presentation notes\nOpening, architecture, evidence demo, questions.\n")
write("report-draft.txt", "Date: 2026-11-26T09:20:00\nCapstone Presentation report draft. Sections: problem, method, results.\n")
write("undated-idea.md", "# Idea\nAsk the Capstone panel about testing.\n")

image("IMG_0921.jpg", ["CAMPUS GATE"], D(9, 21), GATE)
image("IMG_1021.jpg", ["MAIN AUDITORIUM", "Capstone Presentation"], D(10, 21))
image("IMG_1021_copy.jpg", ["MAIN AUDITORIUM", "Capstone Presentation"], D(10, 21), bg="#31424e", camera="Forwarded")
image("IMG_1048.jpg", ["CAPSTONE", "Question Round"], D(10, 48))
image("IMG_1125.jpg", ["CAMPUS CAFE", "Order 42"], D(11, 25), CAFE, bg="#4a5a3c")
# Second camera with a clock three hours ahead of reality.
image("DSC_0012.jpg", ["SCHOOL OF", "ENGINEERING"], D(11, 58), (HOME[0] + .5 * (GATE[0] - HOME[0]), HOME[1] + .5 * (GATE[1] - HOME[1])), camera="OldCam", bg="#6a4b3a")
image("DSC_0013.jpg", ["POSTER WALL"], D(12, 20), GATE, camera="OldCam", bg="#58406a")
image("DSC_0014.jpg", ["STAGE LEFT"], D(13, 5), camera="OldCam", bg="#2f5a5a")
image("Screenshot_0952.png", ["Slide 4 of 12", "Capstone Presentation"], D(9, 52), camera="Phone", size=(900, 1600))
image("Screenshot_1425.png", ["Ticket 8841", "Platform 2"], D(14, 25), camera="Phone", size=(900, 1600), bg="#20304a")
image("no-metadata.jpg", ["GROUP PHOTO"], None)
UP = os.path.join(OUT, "..", "sample-update")
os.makedirs(UP, exist_ok=True)
with open(os.path.join(UP, "late-message.txt"), "w", encoding="utf-8", newline="\n") as f:
    f.write("""26/11/2026, 09:52 - Coordinator: Capstone Presentation rescheduled to 10:30
26/11/2026, 11:15 - Ravi: Your capstone presentation went well
26/11/2026, 12:40 - Prof Rao: Sorry, the Capstone Presentation was not cancelled
""")
print(len(os.listdir(OUT)), "artifacts in", os.path.normpath(OUT))
