# LOCAL ONLY. Run against a fresh local backend started with
#   SEED_ADMIN_EMAIL=admin@accuratepowertech.local SEED_ADMIN_PASSWORD=ChangeMe@123 SEED_ADMIN_NAME="Rahul Admin"
#   REGISTRATION_ENABLED=true JWT_SECRET=<any 32+ characters, e.g. from: openssl rand -hex 48>
# then: python3 scripts/e2e_local.py   (creates roles, users, imports, quotations; checks rights, visibility and log filters)
# Never point it at a real server: it creates demo users and data.
"""End-to-end check of Accurate Powertech against a LOCAL server: creates real data, verifies rules and filters."""
import json, urllib.request, urllib.parse, uuid, io, struct, zlib, datetime, csv, sys

BASE = "http://localhost:8080/api"
results = []

def call(method, path, token=None, body=None, params=None, files=None, raw=False):
    url = BASE + path + ("?" + urllib.parse.urlencode(params) if params else "")
    headers = {}
    data = None
    if token: headers["Authorization"] = "Bearer " + token
    if files:
        b = uuid.uuid4().hex
        parts = []
        for name, (fname, content, ctype) in files.items():
            parts.append(f'--{b}\r\nContent-Disposition: form-data; name="{name}"; filename="{fname}"\r\nContent-Type: {ctype}\r\n\r\n'.encode() + content + b"\r\n")
        data = b"".join(parts) + f"--{b}--\r\n".encode()
        headers["Content-Type"] = "multipart/form-data; boundary=" + b
    elif body is not None:
        data = json.dumps(body).encode(); headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req) as r:
            payload = r.read()
            return r.status, (payload if raw else (json.loads(payload) if payload else None))
    except urllib.error.HTTPError as e:
        payload = e.read()
        try: return e.code, json.loads(payload)
        except Exception: return e.code, payload

def check(name, cond, detail=""):
    results.append((bool(cond), name, detail))
    print(("PASS " if cond else "FAIL ") + name + (f"  [{detail}]" if detail and not cond else ""))

def login(email, pw):
    s, r = call("POST", "/auth/login", body={"email": email, "password": pw})
    return s, r

def first_login(email, temp, new):
    s, r = login(email, temp)
    assert s == 200, (email, s, r)
    t = r["token"]
    s2, _ = call("PUT", "/account/password", t, {"currentPassword": temp, "newPassword": new})
    assert s2 == 200, (email, s2)
    return t

def png(rgb):
    w = h = 8
    raw = b"".join(b"\x00" + bytes(rgb) * w for _ in range(h))
    c = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
    return b"\x89PNG\r\n\x1a\n" + c(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + c(b"IDAT", zlib.compress(raw)) + c(b"IEND", b"")

today = datetime.date.today()
iso_day = lambda d: datetime.datetime.combine(d, datetime.time()).astimezone(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.000Z")

# ---------------------------------------------------------------- 1. admin first sign-in
print("\n== Admin sign-in and password gate")
s, r = login("admin@accuratepowertech.local", "ChangeMe@123")
check("seed admin signs in", s == 200 and r["portal"] == "ADMIN")
check("seed admin must change password", r["mustChangePassword"] is True)
tmp = r["token"]
s, r = call("GET", "/quotations", tmp)
check("locked account blocked from data (403 PASSWORD_CHANGE_REQUIRED)", s == 403 and r.get("message") == "PASSWORD_CHANGE_REQUIRED", (s, r))
s, _ = call("PUT", "/account/password", tmp, {"currentPassword": "wrong-one", "newPassword": "Admin@2026x"})
check("wrong current password refused", s == 403)
s, _ = call("PUT", "/account/password", tmp, {"currentPassword": "ChangeMe@123", "newPassword": "short"})
check("short new password refused", s == 400)
s, _ = call("PUT", "/account/password", tmp, {"currentPassword": "ChangeMe@123", "newPassword": "Admin@2026x"})
check("admin sets own password", s == 200)
ADMIN = tmp
s, me = call("GET", "/me", ADMIN)
check("admin unlocked after change", s == 200 and me["mustChangePassword"] is False and me["portal"] == "ADMIN")

# ---------------------------------------------------------------- 2. company + standard text
print("\n== Company settings and standard text")
logo = call("POST", "/files", ADMIN, files={"file": ("logo.png", png((20, 60, 160)), "image/png")})[1]["key"]
cover = call("POST", "/files", ADMIN, files={"file": ("cover.png", png((240, 180, 30)), "image/png")})[1]["key"]
s, c = call("PUT", "/company", ADMIN, {"companyName": "Accurate Powertech India Pvt Ltd", "address": "Plot 12, MIDC Bhosari, Pune 411026",
        "logoKey": logo, "coverImageKey": cover, "diagramImageKey": None, "signatoryName": "Rahul Deshmukh",
        "signatoryTitle": "Director", "signatoryPhone": "9822011223", "signatoryEmail": "rahul@accuratepowertech.local"})
check("company details saved with logo and cover", s == 200 and c["logoKey"] == logo and c["companyName"].startswith("Accurate"))
s, c = call("PUT", "/company", ADMIN, {"companyName": "Accurate Powertech India Pvt Ltd", "logoKey": "1/../2/x.jpg"})
check("foreign/invalid logo key dropped", s == 200 and c["logoKey"] is None)
call("PUT", "/company", ADMIN, {"companyName": "Accurate Powertech India Pvt Ltd", "address": "Plot 12, MIDC Bhosari, Pune 411026", "logoKey": logo,
     "coverImageKey": cover, "signatoryName": "Rahul Deshmukh", "signatoryTitle": "Director", "signatoryPhone": "9822011223", "signatoryEmail": "rahul@accuratepowertech.local"})
s, secs = call("GET", "/sections", ADMIN)
check("standard sections created for the company", s == 200 and len(secs) >= 5, len(secs) if s == 200 else s)
keys = {x["sectionKey"] for x in secs}
pay = next(x for x in secs if x["sectionKey"] == "PAYMENT")
pay["content"] = "50% advance with purchase order\n40% on material delivery\n10% after commissioning"
s, secs = call("PUT", "/sections", ADMIN, secs)
check("standard text edited", s == 200 and any("50% advance" in (x["content"] or "") for x in secs))
s, warr = call("POST", "/sections", ADMIN, {"title": "Warranty", "content": "Panels: 25 years performance\nInverter: 10 years"})
s2, tmpsec = call("POST", "/sections", ADMIN, {"title": "Temporary", "content": "remove me"})
call("DELETE", f"/sections/{tmpsec['id']}", ADMIN)
s, secs = call("GET", "/sections", ADMIN)
titles = [x["title"] for x in secs]
check("custom section added and another deleted", "Warranty" in titles and "Temporary" not in titles)
s, tpl = call("GET", "/quotations/template", ADMIN)
check("new statement template includes Warranty and BOM/OFFER", s == 200 and any(x["title"] == "Warranty" for x in tpl)
      and {"BOM", "OFFER"} <= {x["kind"] for x in tpl})

# ---------------------------------------------------------------- 2b. templates
print("\n== Templates")
s, tl = call("GET", "/templates", ADMIN)
check("starting templates: 3 types x 2 lines, one default each", s == 200 and len(tl) == 6 and all(t["isDefault"] for t in tl)
      and {(t["docType"], t["businessLine"]) for t in tl} == {(a, b) for a in ("QUOTATION", "PROFORMA", "INVOICE") for b in ("SOLAR", "GENSET")}, len(tl) if s == 200 else s)
qs = next(t for t in tl if t["docType"] == "QUOTATION" and t["businessLine"] == "SOLAR")
check("default solar quotation built from the standard text (incl. Warranty)", any(x["title"] == "Warranty" for x in qs["sections"]) and qs["showCover"] and qs["showLetter"])
pi = next(t for t in tl if t["docType"] == "PROFORMA" and t["businessLine"] == "GENSET")
check("proforma template: no cover/letter, bank details and declaration", not pi["showCover"] and not pi["showLetter"] and {"Bank details", "Declaration"} <= {x["title"] for x in pi["sections"]})
s, t2 = call("POST", "/templates", ADMIN, {"docType": "QUOTATION", "businessLine": "SOLAR", "name": "Solar - residential short", "pdfTitle": "Rooftop solar offer",
              "showCover": False, "showLetter": True, "showPrices": False, "sections": [{"kind": "TEXT", "title": "Why solar", "content": "Lower bills", "style": "PARAGRAPH"},
              {"kind": "BOM", "title": "Items"}, {"kind": "OFFER", "title": "Price"}]})
check("second solar quotation template (not default)", s == 200 and not t2["isDefault"] and len(t2["sections"]) == 3, t2 if s != 200 else None)
check("same name in same type+line refused", call("POST", "/templates", ADMIN, {"docType": "QUOTATION", "businessLine": "SOLAR", "name": "solar - residential SHORT"})[0] == 409)
check("same name in another line allowed", call("POST", "/templates", ADMIN, {"docType": "QUOTATION", "businessLine": "GENSET", "name": "Solar - residential short"})[0] == 200)
s, sec = call("GET", "/quotations/template", ADMIN, params={"line": "SOLAR", "type": "QUOTATION", "templateId": t2["id"]})
check("statement sections from a chosen template", s == 200 and [x["title"] for x in sec] == ["Why solar", "Items", "Price"])
s, up = call("PUT", f"/templates/{t2['id']}", ADMIN, {**t2, "isDefault": True})
s, tl = call("GET", "/templates", ADMIN, params={"type": "QUOTATION", "line": "SOLAR"})
check("making it default moves the default", [t["name"] for t in tl if t["isDefault"]] == ["Solar - residential short"])
s, sec = call("GET", "/quotations/template", ADMIN, params={"line": "SOLAR"})
check("new solar statement now starts from the new default", [x["title"] for x in sec] == ["Why solar", "Items", "Price"])
call("PUT", f"/templates/{qs['id']}", ADMIN, {**qs, "isDefault": True})
s, letters = call("GET", "/templates/letters", ADMIN)
check("built-in cover letter for both lines", s == 200 and set(letters) == {"SOLAR", "GENSET"} and all(x.startswith("Dear Sir,") for x in letters.values()), (s, letters))
check("templates start without a letter of their own", qs["letterText"] is None)
own_letter = "Dear Madam,\n\nOur offer for {capacity} kWp.\n\nWith regards,"
s, up = call("PUT", f"/templates/{t2['id']}", ADMIN, {**t2, "isDefault": False, "letterText": own_letter})
check("template keeps its own cover letter", s == 200 and up["letterText"] == own_letter, (s, up))
s, cp = call("POST", f"/templates/{t2['id']}/clone", ADMIN)
check("duplicated template has the same cover letter", s == 200 and cp["letterText"] == own_letter, (s, cp))
call("DELETE", f"/templates/{cp['id']}", ADMIN)
s, up = call("PUT", f"/templates/{t2['id']}", ADMIN, {**t2, "isDefault": False, "letterText": letters["SOLAR"]})
check("an unchanged built-in letter is not stored", s == 200 and up["letterText"] is None, (s, up))
check("cover letter over 5000 characters refused", call("PUT", f"/templates/{t2['id']}", ADMIN, {**t2, "letterText": "x" * 5001})[0] == 400)
check("inactive default refused", call("PUT", f"/templates/{qs['id']}", ADMIN, {**qs, "isDefault": True, "active": False})[0] == 400)
check("last template of a type+line cannot be deleted", call("DELETE", f"/templates/{pi['id']}", ADMIN)[0] == 400)
s, cl = call("POST", f"/templates/{t2['id']}/clone", ADMIN)
check("duplicate a template", s == 200 and cl["name"].endswith("(copy)") and len(cl["sections"]) == 3 and not cl["isDefault"])
check("delete a non-default template", call("DELETE", f"/templates/{cl['id']}", ADMIN)[0] == 200)

# ---------------------------------------------------------------- 3. roles
print("\n== Roles")
s, roles = call("GET", "/admin/roles", ADMIN)
rid = {r["name"]: r["id"] for r in roles}
check("built-in roles exist", {"Admin", "Manager", "Sales Executive"} <= set(rid))
s, viewer = call("POST", "/admin/roles", ADMIN, {"name": "Auditor", "description": "Read-only, all quotations", "quotationScope": "ALL",
                                                   "rights": ["QUOTATIONS:VIEW", "PDF:VIEW", "TEMPLATE_DATA:VIEW"]})
check("custom role Auditor created", s == 200 and viewer["quotationScope"] == "ALL" and len(viewer["rights"]) == 3)
rid["Auditor"] = viewer["id"]
s, _ = call("POST", "/admin/roles", ADMIN, {"name": "auditor", "quotationScope": "OWN", "rights": []})
check("duplicate role name (case-insensitive) refused", s == 409)
s, _ = call("POST", "/admin/roles", ADMIN, {"name": "Bad", "rights": ["USERS:VIEW"]})
check("admin-only right refused on a custom role", s == 400)
s, _ = call("POST", "/admin/roles", ADMIN, {"name": "Bad2", "rights": ["NOPE:VIEW"]})
check("unknown right refused", s == 400)
s, _ = call("PUT", f"/admin/roles/{rid['Admin']}", ADMIN, {"name": "Boss", "rights": []})
check("built-in Admin role cannot be edited", s == 400)
s, spare = call("POST", "/admin/roles", ADMIN, {"name": "Spare", "quotationScope": "OWN", "rights": ["QUOTATIONS:VIEW"]})

def okay(qid):
    """Approves a saved quotation the short way: the admin saves it with submit."""
    r = call("PUT", f"/quotations/{qid}", ADMIN, call("GET", f"/quotations/{qid}", ADMIN)[1], params={"submit": "true"})
    if r[0] != 200 or r[1]["approvalStatus"] != "APPROVED": print("  could not approve quotation", qid, r)

# ---------------------------------------------------------------- 4. users (single)
print("\n== Rights grid follows the menu")
s, mods = call("GET", "/admin/modules", ADMIN)
check("modules in menu order with menu names", s == 200 and [m["label"] for m in mods] == ["Users & Grant access", "Roles & rights", "Activity log", "Enquiries", "Statements",
      "Statement PDF", "Revision history", "Rental contracts", "Rent billing & payments", "Products", "Parts", "Customers", "Templates", "Genset fleet", "Company details", "Email", "WhatsApp"], [m["label"] for m in mods] if s == 200 else s)
check("menu groups", [m["group"] for m in mods][:4] == ["Administration"] * 3 + ["Workspace"] and {m["group"] for m in mods} == {"Administration", "Workspace", "Masters", "Settings", "Communication"})
check("screens not built yet are marked", {m["key"] for m in mods if not m["ready"]} == {"REVISIONS", "EMAIL", "WHATSAPP"})
mgr_rights = set(next(r for r in call("GET", "/admin/roles", ADMIN)[1] if r["name"] == "Manager")["rights"])
check("Manager has the new Enquiries and Parts rights", {"ENQUIRIES:VIEW", "ENQUIRIES:DELETE", "PARTS:VIEW", "PARTS:DELETE"} <= mgr_rights)

print("\n== Users: single create")
people = {}
def add(name, email, mobile, role, desig="", dept=""):
    s, r = call("POST", "/admin/users", ADMIN, {"name": name, "email": email, "mobile": mobile, "designation": desig, "department": dept, "roleId": rid[role]})
    if s == 200: people[email] = {"id": r["user"]["id"], "temp": r["tempPassword"], "name": name}
    return s, r
s, r = add("Priya Kulkarni", "priya@accuratepowertech.local", "9811100001", "Manager", "Sales Manager", "Sales")
check("manager created with temp password", s == 200 and len(r["tempPassword"]) == 10 and r["user"]["mustChangePassword"])
check("sales exec Amit created", add("Amit Patil", "amit@accuratepowertech.local", "9811100002", "Sales Executive", "Executive", "Sales")[0] == 200)
check("sales exec Sneha created", add("Sneha Joshi", "sneha@accuratepowertech.local", "9811100003", "Sales Executive", "Executive", "Sales")[0] == 200)
check("auditor Vikram created", add("Vikram Rao", "vikram@accuratepowertech.local", "9811100004", "Auditor", "Accounts", "Finance")[0] == 200)
check("duplicate email refused", add("X", "AMIT@accuratepowertech.local", "9811100099", "Manager")[0] == 409)
check("duplicate mobile refused", add("X", "x1@accuratepowertech.local", "+91 98111 00002", "Manager")[0] == 409)
check("invalid email refused", add("X", "not-an-email", "9811100098", "Manager")[0] == 400)
check("bad mobile refused", add("X", "x2@accuratepowertech.local", "12ab", "Manager")[0] == 400)
s, _ = call("POST", "/admin/users", ADMIN, {"name": "X", "email": "x3@accuratepowertech.local", "mobile": "9811100097", "roleId": None})
check("missing role refused", s == 400)

# ---------------------------------------------------------------- 5. bulk import
print("\n== Users: bulk import")
s, tpl_csv = call("GET", "/admin/users/import/template", ADMIN, params={"format": "csv"}, raw=True)
check("CSV template downloads", s == 200 and tpl_csv.startswith(b"Name,Email,Mobile"))
s, tpl_x = call("GET", "/admin/users/import/template", ADMIN, params={"format": "xlsx"}, raw=True)
check("Excel template downloads", s == 200 and tpl_x[:2] == b"PK")
rows = [["Name", "Email", "Mobile", "Designation", "Department", "Role"],
        ["Kiran More", "kiran@accuratepowertech.local", "9822200001", "Engineer", "Projects", "Sales Executive"],
        ["Neha Shah", "neha@accuratepowertech.local", "9822200002", "Engineer", "Projects", "Manager"],
        ["Omkar Pawar", "omkar@accuratepowertech.local", "9822200003", "Trainee", "Projects", "auditor"],
        ["Dup In File", "kiran@accuratepowertech.local", "9822200004", "", "", "Manager"],
        ["Existing", "amit@accuratepowertech.local", "9822200005", "", "", "Manager"],
        ["Bad Mobile", "badmob@accuratepowertech.local", "12", "", "", "Manager"],
        ["Bad Role", "badrole@accuratepowertech.local", "9822200006", "", "", "Director"],
        ["", "noname@accuratepowertech.local", "9822200007", "", "", "Manager"],
        ["Dup Mobile", "dupmob@accuratepowertech.local", "+91 98111 00001", "", "", "Manager"]]
buf = io.StringIO(); csv.writer(buf).writerows(rows)
f = {"file": ("users.csv", buf.getvalue().encode(), "text/csv")}
s, rep = call("POST", "/admin/users/import", ADMIN, params={"commit": "false"}, files=f)
check("import check: 9 rows, 3 valid, 6 invalid", s == 200 and (rep["total"], rep["valid"], rep["invalid"]) == (9, 3, 6), (rep.get("total"), rep.get("valid"), rep.get("invalid")))
errs = {r["email"]: r["errors"] for r in rep["rows"]}
check("import errors name the problem", any("Duplicate email within the file" in e for e in errs["kiran@accuratepowertech.local"] if e) or
      "Duplicate email within the file" in errs.get("kiran@accuratepowertech.local", []) or
      any("Duplicate email within the file" in x for r in rep["rows"] for x in r["errors"]))
check("import flags existing email", "Email is already registered" in errs["amit@accuratepowertech.local"])
check("import flags unknown role", any("does not exist" in x for x in errs["badrole@accuratepowertech.local"]))
check("import flags existing mobile", any("already used" in x for x in errs["dupmob@accuratepowertech.local"]))
s, _ = call("GET", "/admin/users", ADMIN)
check("check-only import created nobody", len(_) == 5, len(_))
s, rep = call("POST", "/admin/users/import", ADMIN, params={"commit": "true"}, files=f)
check("import commit created 3 users with temp passwords", s == 200 and rep["created"] == 3 and sum(1 for r in rep["rows"] if r["tempPassword"]) == 3)
for r in rep["rows"]:
    if r["tempPassword"]: people[r["email"]] = {"temp": r["tempPassword"], "name": r["name"]}
s, users = call("GET", "/admin/users", ADMIN)
uid = {u["email"]: u["id"] for u in users}
for e in people: people[e]["id"] = uid[e]
check("8 users in the company now", len(users) == 8, len(users))
check("imported 'auditor' matched role Auditor case-insensitively", next(u for u in users if u["email"] == "omkar@accuratepowertech.local")["roleName"] == "Auditor")

# ---------------------------------------------------------------- 6. first sign-in for everyone
print("\n== First sign-in")
tok = {}
for e, p in people.items():
    tok[e] = first_login(e, p["temp"], "Welcome@2026")
check("every new user set a password", len(tok) == 7)
s, r = login("amit@accuratepowertech.local", "Welcome@2026")
check("sales exec signs into EMPLOYEE portal", s == 200 and r["portal"] == "EMPLOYEE" and not r["mustChangePassword"])
AMIT, SNEHA, PRIYA, VIKRAM = (tok[f"{n}@accuratepowertech.local"] for n in ("amit", "sneha", "priya", "vikram"))

# ---------------------------------------------------------------- 7. quotations by different people
print("\n== Quotations")
def quote(token, client, loc, kw, items, phone="9876500000"):
    s, t = call("GET", "/quotations/template", token)
    body = {"clientName": client, "clientAddress": f"{loc}, Maharashtra", "contactPerson": "Mr. Shinde", "phone": phone,
            "projectLocation": loc, "capacityKw": kw, "gstPercent": 8.9, "showItemPrices": True, "sections": t,
            "items": [{"equipment": e, "specification": sp, "make": mk, "uom": "Nos.", "qty": q, "unitPrice": p, "imageKey": img} for e, sp, mk, q, p, img in items]}
    return call("POST", "/quotations", token, body)
panel = call("POST", "/files", AMIT, files={"file": ("panel.png", png((30, 30, 90)), "image/png")})[1]["key"]
s, q1 = quote(AMIT, "Shree Sai Industries", "Chakan", 50, [("Mono PERC Panel 540W", "Bifacial, 144 cells", "Waaree", 93, 14500, panel),
                                                         ("String Inverter 50kW", "3-phase", "Sungrow", 1, 285000, None)])
check("Amit creates quotation with photo", s == 200 and q1["refNo"].startswith("QTN/") and q1["items"][0]["imageKey"] == panel, s)
check("totals: subtotal, 8.9% GST, total", s == 200 and abs(q1["subtotal"] - 1633500) < 0.01 and abs(q1["gstAmount"] - 145381.50) < 0.01 and abs(q1["total"] - 1778881.50) < 0.01,
      (q1.get("subtotal"), q1.get("gstAmount"), q1.get("total")))
s, q2 = quote(AMIT, "Green Valley School", "Hinjewadi", 20, [("Mono PERC Panel 540W", "Bifacial", "Waaree", 37, 14500, None)])
s, q3 = quote(SNEHA, "Patil Agro Foods", "Baramati", 100, [("Mono PERC Panel 550W", "TOPCon", "Adani", 182, 15200, None),
                                                           ("Structure", "Hot-dip galvanised", "Local", 1, 450000, None)])
s, q4 = quote(PRIYA, "Metro Hospital", "Kothrud", 75, [("String Inverter 75kW", "3-phase", "Growatt", 1, 390000, None)])
check("4 quotations created by 3 people", all(x.get("id") for x in (q1, q2, q3, q4)))
refs = [q1["refNo"], q2["refNo"], q3["refNo"], q4["refNo"]]
check("reference numbers unique and sequential", refs == [f"QTN/{today.year}/{n}" for n in (1, 2, 3, 4)], refs)
s, _ = quote(AMIT, "Bad Phone", "Pune", 10, [], phone="98765-4321")
check("phone with symbols refused", s == 400)
s, _ = call("POST", "/quotations", AMIT, {"clientName": "Neg", "capacityKw": -5})
check("negative capacity refused", s == 400)
neg = lambda qty, price: {"clientName": "Neg item", "items": [{"equipment": "Panel", "qty": qty, "unitPrice": price}]}
s, r = call("POST", "/quotations", AMIT, neg(-1, 100))
check("negative item quantity refused, naming the item", s == 400 and "Quantity of \"Panel\"" in r["message"], (s, r))
s, r = call("POST", "/quotations", AMIT, neg(1, -100))
check("negative item unit price refused, naming the item", s == 400 and "Unit price of \"Panel\"" in r["message"], (s, r))
s, _ = call("POST", "/quotations", AMIT, neg(-1, -100))
check("two negatives that give a positive amount are refused too", s == 400)
s, _ = call("PUT", f"/quotations/{q1['id']}", AMIT, {**q1, "items": [{**q1["items"][0], "unitPrice": -1}]})
check("negative unit price refused when a quotation is edited", s == 400 and len(call("GET", f"/quotations/{q1['id']}", AMIT)[1]["items"]) == 2)
s, stolen = call("POST", "/quotations", SNEHA, {"clientName": "Sneha photo test", "items": [{"equipment": "x", "qty": 1, "unitPrice": 1, "imageKey": "1/../" + panel}]})
check("traversal image key not stored on a quotation", s == 200 and stolen["items"][0]["imageKey"] is None)
call("DELETE", f"/quotations/{stolen['id']}", ADMIN)

# ---------------------------------------------------------------- 7b. business lines (solar + genset)
print("\n== Business lines")
s, gt = call("GET", "/quotations/template", AMIT, params={"line": "GENSET"})
gtitles = [x["title"] for x in gt]
check("genset template has genset text", s == 200 and "Offer Brief" in gtitles and "Bill of Material" in gtitles and "Service Support" in gtitles, gtitles)
check("solar custom section (Warranty) not in genset template", "Warranty" not in gtitles)
check("solar template unchanged", any(x["title"] == "Project's Brief" for x in call("GET", "/quotations/template", AMIT)[1]))
s, gs = call("GET", "/sections", ADMIN, params={"line": "GENSET"})
check("genset standard text separate from solar", s == 200 and {x["businessLine"] for x in gs} == {"GENSET"} and len(gs) == 7, len(gs) if s == 200 else s)
gb = next(x for x in gs if x["sectionKey"] == "PAYMENT"); gb["content"] = "40% advance\n60% before dispatch"
call("PUT", "/sections", ADMIN, gs, params={"line": "GENSET"})
s, ss2 = call("GET", "/sections", ADMIN, params={"line": "SOLAR"})
check("editing genset text leaves solar text alone", "50% advance" in next(x for x in ss2 if x["sectionKey"] == "PAYMENT")["content"])
s, gq = call("POST", "/quotations", AMIT, {"businessLine": "GENSET", "clientName": "Metro Hospital Annexe", "projectLocation": "Kothrud", "capacityKw": 125, "gstPercent": 18,
             "sections": call("GET", "/quotations/template", AMIT, params={"line": "GENSET"})[1],
             "items": [{"equipment": "KOEL iGreen 125 kVA DG set", "specification": "4R1040TAG2, CPCB IV+", "make": "Kirloskar", "uom": "Nos.", "qty": 1, "unitPrice": 1450000}]})
check("genset quotation saved with its line", s == 200 and gq["businessLine"] == "GENSET" and abs(gq["total"] - 1711000) < 0.01, (s, gq.get("businessLine"), gq.get("total")))
check("a draft cannot be downloaded (409)", call("GET", f"/quotations/{gq['id']}/pdf", AMIT, raw=True)[0] == 409)
okay(gq["id"])
s, lst = call("GET", "/quotations", AMIT)
check("list carries the line", s == 200 and {x["businessLine"] for x in lst} == {"SOLAR", "GENSET"})
s, pdf = call("GET", f"/quotations/{gq['id']}/pdf", AMIT, raw=True)
check("genset PDF generated", s == 200 and pdf[:4] == b"%PDF")
open(__import__("os").environ.get("E2E_PDF_OUT", "/dev/null"), "wb").write(pdf)
s, bad = call("POST", "/quotations", AMIT, {"businessLine": "nonsense", "clientName": "Line test"})
check("unknown line falls back to SOLAR", s == 200 and bad["businessLine"] == "SOLAR")
call("DELETE", f"/quotations/{bad['id']}", ADMIN)
s, cl = call("POST", f"/quotations/{gq['id']}/clone", AMIT)
check("duplicate keeps the line", s == 200 and cl["businessLine"] == "GENSET")
call("DELETE", f"/quotations/{cl['id']}", ADMIN)

# ---------------------------------------------------------------- 8. visibility (OWN vs ALL)
print("\n== Visibility by role")
ids = lambda t: sorted(x["id"] for x in call("GET", "/quotations", t)[1])
check("Amit (OWN) sees only his 3", ids(AMIT) == sorted([q1["id"], q2["id"], gq["id"]]), ids(AMIT))
check("Sneha (OWN) sees only her 1", ids(SNEHA) == [q3["id"]])
check("Priya (Manager, ALL) sees all 5", len(ids(PRIYA)) == 5)
check("Vikram (Auditor, ALL) sees all 5", len(ids(VIKRAM)) == 5)
check("Admin sees all 5", len(ids(ADMIN)) == 5)
check("Amit opening Sneha's quotation gets 404", call("GET", f"/quotations/{q3['id']}", AMIT)[0] == 404)
check("Amit editing Sneha's quotation gets 404", call("PUT", f"/quotations/{q3['id']}", AMIT, {"clientName": "hack"})[0] == 404)
s, lst = call("GET", "/quotations", PRIYA)
check("list shows who created each", {x["createdBy"] for x in lst} == {"Amit Patil", "Sneha Joshi", "Priya Kulkarni"})
s, d = call("GET", "/dashboard", AMIT)
check("Amit's dashboard counts only his", s == 200 and d["totalCount"] == 3)
s, d = call("GET", "/dashboard", ADMIN)
check("Admin dashboard counts all, 5 distinct clients", s == 200 and d["totalCount"] == 5 and d["clients"] == 5)
s, cat = call("GET", "/catalog", SNEHA)
check("catalog offers equipment used before", s == 200 and any(x["equipment"] == "Mono PERC Panel 540W" for x in cat))

# ---------------------------------------------------------------- 9. rights
print("\n== Rights and per-user grants/revokes")
check("Auditor cannot create", call("POST", "/quotations", VIKRAM, {"clientName": "x"})[0] == 403)
check("Auditor cannot edit", call("PUT", f"/quotations/{q1['id']}", VIKRAM, {"clientName": "x"})[0] == 403)
check("Auditor can preview PDF", call("GET", f"/quotations/{q1['id']}/pdf", VIKRAM, params={"inline": "true"}, raw=True)[0] == 200)
check("Auditor cannot download PDF", call("GET", f"/quotations/{q1['id']}/pdf", VIKRAM, raw=True)[0] == 403)
check("Sales exec cannot delete", call("DELETE", f"/quotations/{q2['id']}", AMIT)[0] == 403)
check("Sales exec cannot open admin APIs", call("GET", "/admin/users", AMIT)[0] == 403)
check("Manager cannot open admin APIs", call("GET", "/admin/roles", PRIYA)[0] == 403)
s, det = call("GET", f"/admin/users/{people['amit@accuratepowertech.local']['id']}", ADMIN)
want = sorted(set(det["permissions"]) | {"QUOTATIONS:DELETE"})
s, det = call("PUT", f"/admin/users/{people['amit@accuratepowertech.local']['id']}/permissions", ADMIN, {"rights": want})
check("grant QUOTATIONS:DELETE to Amit recorded as a grant", s == 200 and det["grants"] == ["QUOTATIONS:DELETE"])
check("Amit can delete after grant", call("DELETE", f"/quotations/{q2['id']}", AMIT)[0] == 200)
s, det = call("GET", f"/admin/users/{people['sneha@accuratepowertech.local']['id']}", ADMIN)
s, det = call("PUT", f"/admin/users/{people['sneha@accuratepowertech.local']['id']}/permissions", ADMIN, {"rights": [x for x in det["permissions"] if x != "PDF:DOWNLOAD"]})
check("revoke PDF:DOWNLOAD from Sneha recorded as a revoke", s == 200 and det["revokes"] == ["PDF:DOWNLOAD"])
check("Sneha cannot download after revoke", call("GET", f"/quotations/{q3['id']}/pdf", SNEHA, raw=True)[0] == 403)
okay(q3["id"])
s, pdf = call("GET", f"/quotations/{q3['id']}/pdf", PRIYA, raw=True)
check("Manager downloads a real PDF", s == 200 and pdf[:4] == b"%PDF" and len(pdf) > 3000)
s, _ = call("PUT", f"/admin/users/{people['sneha@accuratepowertech.local']['id']}/permissions", ADMIN, {"rights": ["USERS:VIEW"]})
check("admin-only right cannot be granted to a user", s == 400)
s, det = call("POST", f"/admin/users/{people['sneha@accuratepowertech.local']['id']}/permissions/reset", ADMIN)
check("reset to role defaults clears grants and revokes", s == 200 and not det["grants"] and not det["revokes"])

# ---------------------------------------------------------------- 10. account lifecycle
print("\n== Deactivate, reset password, role change")
sid = people["sneha@accuratepowertech.local"]["id"]
s, u = call("POST", f"/admin/users/{sid}/active", ADMIN, {"active": False})
check("deactivate Sneha", s == 200 and u["active"] is False)
check("Sneha's open session stops working (401)", call("GET", "/quotations", SNEHA)[0] == 401)
s, r = login("sneha@accuratepowertech.local", "Welcome@2026")
check("deactivated user cannot sign in (403)", s == 403)
call("POST", f"/admin/users/{sid}/active", ADMIN, {"active": True})
s, r = login("sneha@accuratepowertech.local", "Welcome@2026")
check("reactivated user signs in", s == 200); SNEHA = r["token"]
aid = people["amit@accuratepowertech.local"]["id"]
s, r = call("POST", f"/admin/users/{aid}/reset-password", ADMIN)
check("reset Amit's password gives new temp", s == 200 and len(r["tempPassword"]) == 10)
check("Amit's old session revoked", call("GET", "/me", AMIT)[0] == 401)
check("old password no longer works", login("amit@accuratepowertech.local", "Welcome@2026")[0] == 401)
AMIT = first_login("amit@accuratepowertech.local", r["tempPassword"], "Welcome@2027")
check("Amit back in with new password", call("GET", "/me", AMIT)[0] == 200)
vid = people["vikram@accuratepowertech.local"]["id"]
s, u = call("PUT", f"/admin/users/{vid}", ADMIN, {"name": "Vikram Rao", "email": "vikram@accuratepowertech.local", "mobile": "9811100004",
                                                    "designation": "Accounts", "department": "Finance", "roleId": rid["Sales Executive"]})
check("role change Auditor -> Sales Executive", s == 200 and u["roleName"] == "Sales Executive")
check("role change signs the person out", call("GET", "/me", VIKRAM)[0] == 401)
VIKRAM = login("vikram@accuratepowertech.local", "Welcome@2026")[1]["token"]
check("after role change Vikram sees only own (0)", ids(VIKRAM) == [])
check("admin cannot deactivate self", call("POST", f"/admin/users/{me['id']}/active", ADMIN, {"active": False})[0] == 400)
s, _ = call("PUT", f"/admin/users/{me['id']}", ADMIN, {"name": "Rahul Admin", "email": "admin@accuratepowertech.local", "mobile": "9800000000", "roleId": rid["Manager"]})
check("admin cannot change own role / remove last admin", s == 400)
check("role with users cannot be deleted", call("DELETE", f"/admin/roles/{rid['Sales Executive']}", ADMIN)[0] == 400)
check("unused role deleted", call("DELETE", f"/admin/roles/{spare['id']}", ADMIN)[0] == 200)
s, _ = call("POST", "/auth/logout", PRIYA)
check("sign-out revokes the token", call("GET", "/me", PRIYA)[0] == 401)
PRIYA = login("priya@accuratepowertech.local", "Welcome@2026")[1]["token"]
login("priya@accuratepowertech.local", "wrong-password")

# ---------------------------------------------------------------- 10b. Grant access (role + rights in one save)
print("\n== Grant access")
kid = people["kiran@accuratepowertech.local"]["id"]
KIRAN = login("kiran@accuratepowertech.local", "Welcome@2026")[1]["token"]
s, mg = call("GET", "/admin/roles", ADMIN); mgr = next(r for r in mg if r["name"] == "Manager")
want = [k for k in mgr["rights"] if k != "QUOTATIONS:DELETE"] + []
s, d = call("PUT", f"/admin/users/{kid}/access", ADMIN, {"roleId": mgr["id"], "rights": want})
check("grant access: role Sales Exec -> Manager minus delete", s == 200 and d["user"]["roleName"] == "Manager" and d["revokes"] == ["QUOTATIONS:DELETE"] and not d["grants"], (s, d.get("revokes") if s == 200 else d))
check("role change through grant access signs the user out", call("GET", "/me", KIRAN)[0] == 401)
KIRAN = login("kiran@accuratepowertech.local", "Welcome@2026")[1]["token"]
check("new role applies: Kiran (Manager, ALL) sees every quotation", len(ids(KIRAN)) == len(ids(ADMIN)))
check("revoked right applies: Kiran cannot delete", call("DELETE", f"/quotations/{q1['id']}", KIRAN)[0] == 403)
s, d = call("PUT", f"/admin/users/{kid}/access", ADMIN, {"roleId": mgr["id"], "rights": mgr["rights"]})
check("same role, rights only: no sign-out", s == 200 and not d["revokes"] and call("GET", "/me", KIRAN)[0] == 200)
s, se = call("GET", "/admin/roles", ADMIN); sales = next(r for r in se if r["name"] == "Sales Executive")
s, d = call("PUT", f"/admin/users/{kid}/access", ADMIN, {"roleId": sales["id"], "rights": sales["rights"] + ["CUSTOMERS:DELETE"]})
check("back to Sales Exec with an extra grant", s == 200 and d["user"]["roleName"] == "Sales Executive" and d["grants"] == ["CUSTOMERS:DELETE"])
check("admin-only right refused", call("PUT", f"/admin/users/{kid}/access", ADMIN, {"roleId": sales["id"], "rights": ["USERS:VIEW"]})[0] == 400)
check("unknown right refused", call("PUT", f"/admin/users/{kid}/access", ADMIN, {"roleId": sales["id"], "rights": ["NOPE:VIEW"]})[0] == 400)
check("missing role refused", call("PUT", f"/admin/users/{kid}/access", ADMIN, {"roleId": None, "rights": []})[0] == 400)
check("admin cannot change own role here", call("PUT", f"/admin/users/{me['id']}/access", ADMIN, {"roleId": sales["id"], "rights": []})[0] == 400)
check("non-admin cannot grant access", call("PUT", f"/admin/users/{kid}/access", PRIYA, {"roleId": sales["id"], "rights": []})[0] == 403)
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"q": "Kiran More: role", "size": 50})
check("grant access recorded in audit trail", s == 200 and a["total"] >= 3)

# ---------------------------------------------------------------- 11. activity log filters
print("\n== Activity log filters")
pid = people["priya@accuratepowertech.local"]["id"]
s, ss = call("GET", "/admin/activity/sessions", ADMIN, params={"size": 200})
check("sign-in history recorded", s == 200 and ss["total"] >= 13, ss.get("total"))
s, sp = call("GET", "/admin/activity/sessions", ADMIN, params={"userId": pid, "size": 200})
check("sessions filter by user", s == 200 and sp["total"] >= 2 and all(x["userId"] == pid for x in sp["items"]))
check("sign-out recorded with reason", any(x["signOutReason"] == "SIGN_OUT" for x in sp["items"]))
s, sx = call("GET", "/admin/activity/sessions", ADMIN, params={"userId": sid, "size": 200})
check("deactivation closed Sneha's session with reason", any(x["signOutReason"] == "DEACTIVATED" for x in sx["items"]))
s, sd = call("GET", "/admin/activity/sessions", ADMIN, params={"from": iso_day(today), "to": iso_day(today + datetime.timedelta(days=1)), "size": 200})
check("sessions date filter: today = all", s == 200 and sd["total"] == ss["total"])
s, sy = call("GET", "/admin/activity/sessions", ADMIN, params={"to": iso_day(today), "size": 200})
check("sessions date filter: before today = none", s == 200 and sy["total"] == 0)
s, p1 = call("GET", "/admin/activity/sessions", ADMIN, params={"page": 0, "size": 5})
s, p2 = call("GET", "/admin/activity/sessions", ADMIN, params={"page": 1, "size": 5})
check("sessions pagination", len(p1["items"]) == 5 and len(p2["items"]) == 5 and not ({x["id"] for x in p1["items"]} & {x["id"] for x in p2["items"]}))
s, al = call("GET", "/admin/activity/audit", ADMIN, params={"size": 200})
check("audit trail recorded", s == 200 and al["total"] >= 25, al.get("total"))
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"module": "QUOTATIONS", "action": "CREATE", "size": 200})
check("audit filter module+action (8 creates incl. dropped test ones)", s == 200 and a["total"] == 8 and all(x["module"] == "QUOTATIONS" and x["action"] == "CREATE" for x in a["items"]), a.get("total"))
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"userId": aid, "module": "QUOTATIONS", "size": 200})
check("audit filter by user (Amit: 5 creates + 1 delete)", s == 200 and sorted(x["action"] for x in a["items"]) == ["CREATE"] * 5 + ["DELETE"], [x["action"] for x in a["items"]])
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"q": "metro hospital", "size": 200})
check("audit text search (case-insensitive)", s == 200 and a["total"] >= 1 and all("metro hospital" in (x["detail"] or "").lower() for x in a["items"]))
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"module": "AUTH", "action": "LOGIN_FAILED", "size": 200})
check("failed sign-ins logged under AUTH", s == 200 and a["total"] >= 3, a.get("total"))
for act in ("DEACTIVATE", "ACTIVATE", "RESET_PASSWORD", "PERMISSIONS", "IMPORT", "PASSWORD_CHANGE", "DOWNLOAD", "DELETE"):
    s, a = call("GET", "/admin/activity/audit", ADMIN, params={"action": act, "size": 1})
    check(f"audit has {act} entries", s == 200 and a["total"] >= 1)
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"from": iso_day(today + datetime.timedelta(days=1)), "size": 200})
check("audit date filter: tomorrow = none", s == 200 and a["total"] == 0)
s, csvb = call("GET", "/admin/activity/audit.csv", ADMIN, params={"module": "QUOTATIONS"}, raw=True)
lines = csvb.decode("utf-8-sig").strip().splitlines()
s2, a = call("GET", "/admin/activity/audit", ADMIN, params={"module": "QUOTATIONS", "size": 200})
check("CSV export honours filters (rows = filtered count)", s == 200 and len(lines) - 1 == a["total"], (len(lines) - 1, a["total"]))
s, ov = call("GET", "/admin/overview", ADMIN)
check("overview counts users/roles/admins", s == 200 and ov["users"] == 8 and ov["activeUsers"] == 8 and ov["roles"] == 4 and ov["admins"] == 1, ov if s == 200 else s)

s, zero = call("POST", "/quotations", AMIT, neg(1, 0))
check("a zero price stays allowed", s == 200 and float(zero["total"]) == 0)
call("DELETE", f"/quotations/{zero['id']}", ADMIN)

# ---------------------------------------------------------------- 11b. Masters > Customers
print("\n== Customers")
cust = lambda token, body: call("POST", "/customers", token, body)
s, c1 = cust(PRIYA, {"name": "Shree Sai Industries", "contactPerson": "Mr. Shinde", "phone": "9876500000", "email": "Purchase@ShreeSai.local",
                     "gstin": "27abcde1234f1z5", "address": "Plot 4, MIDC Chakan", "city": "Chakan", "notes": "Prefers Waaree panels"})
check("manager adds a customer (GSTIN upper-cased, email lower-cased)", s == 200 and c1["gstin"] == "27ABCDE1234F1Z5" and c1["email"] == "purchase@shreesai.local", (s, c1))
check("first customer gets code CUST-0001", c1["code"] == "CUST-0001", c1.get("code"))
s, c2 = cust(SNEHA, {"name": "Patil Agro Foods", "phone": "9822000001", "city": "Baramati"})
check("sales exec adds a customer", s == 200)
s, c3 = cust(PRIYA, {"name": "Metro Hospital", "city": "Kothrud"})
check("codes run on: CUST-0002, CUST-0003", c2["code"] == "CUST-0002" and c3["code"] == "CUST-0003", (c2.get("code"), c3.get("code")))
s, cc = cust(PRIYA, {"name": "Custom Code Co", "code": "pune-key-01"})
check("own code accepted (upper-cased)", s == 200 and cc["code"] == "PUNE-KEY-01")
check("duplicate code refused (case-insensitive)", cust(PRIYA, {"name": "Another", "code": "Pune-Key-01"})[0] == 409)
check("invalid code refused", cust(PRIYA, {"name": "Bad code", "code": "a b c"})[0] == 400)
s, c4 = cust(PRIYA, {"name": "After custom"})
check("automatic codes ignore custom ones", s == 200 and c4["code"] == "CUST-0004", c4.get("code"))
s, ed = call("PUT", f"/customers/{c1['id']}", PRIYA, {"name": "Shree Sai Industries", "city": "Chakan"})
check("edit without a code keeps the code", s == 200 and ed["code"] == "CUST-0001")
call("DELETE", f"/customers/{cc['id']}", PRIYA); call("DELETE", f"/customers/{c4['id']}", PRIYA)
check("duplicate name refused (case-insensitive)", cust(PRIYA, {"name": "shree sai industries"})[0] == 409)
check("missing name refused", cust(PRIYA, {"name": "  "})[0] == 400)
check("bad phone refused", cust(PRIYA, {"name": "X1", "phone": "98-765"})[0] == 400)
check("bad email refused", cust(PRIYA, {"name": "X2", "email": "nope"})[0] == 400)
check("bad GSTIN refused", cust(PRIYA, {"name": "X3", "gstin": "12345"})[0] == 400)
s, lst = call("GET", "/customers", SNEHA)
check("list sorted by name, shared across the company", s == 200 and [x["name"] for x in lst] == ["Metro Hospital", "Patil Agro Foods", "Shree Sai Industries"], [x["name"] for x in lst] if s == 200 else s)
s, u = call("PUT", f"/customers/{c2['id']}", SNEHA, {"name": "Patil Agro Foods Pvt Ltd", "phone": "9822000001", "city": "Baramati"})
check("sales exec edits a customer", s == 200 and u["name"] == "Patil Agro Foods Pvt Ltd")
check("rename onto an existing name refused", call("PUT", f"/customers/{c2['id']}", SNEHA, {"name": "Metro Hospital"})[0] == 409)
check("sales exec cannot delete (no CUSTOMERS:DELETE)", call("DELETE", f"/customers/{c3['id']}", SNEHA)[0] == 403)
check("manager deletes a customer", call("DELETE", f"/customers/{c3['id']}", PRIYA)[0] == 200)
check("deleted customer is gone", call("GET", f"/customers/{c3['id']}", PRIYA)[0] == 404)
s, ar = call("POST", "/admin/roles", ADMIN, {"name": "Reports only", "quotationScope": "ALL", "rights": ["QUOTATIONS:VIEW"]})
s, ru = call("POST", "/admin/users", ADMIN, {"name": "Reena Iyer", "email": "reena@accuratepowertech.local", "mobile": "9811100077", "roleId": ar["id"]})
REENA = first_login("reena@accuratepowertech.local", ru["tempPassword"], "Welcome@2026")
check("no CUSTOMERS rights and no quotation create/edit: list refused", call("GET", "/customers", REENA)[0] == 403)
check("no CUSTOMERS rights: create refused", cust(REENA, {"name": "Y"})[0] == 403)
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"module": "CUSTOMERS", "size": 200})
check("customer changes in the audit trail (5 create, 2 edit, 3 delete)", s == 200 and sorted(x["action"] for x in a["items"]) == ["CREATE"] * 5 + ["DELETE"] * 3 + ["EDIT"] * 2, [x["action"] for x in a["items"]] if s == 200 else s)

# ---------------------------------------------------------------- 11c. Masters > Parts and Products
print("\n== Parts")
part = lambda token, body: call("POST", "/parts", token, body)
def mk(name, line, price, **kw):
    s, r = part(PRIYA, {"name": name, "businessLine": line, "unitPrice": price, **kw}); assert s == 200, (name, s, r); return r
eng = mk("Engine 4R1040TAG2", "GENSET", 620000, category="Engine", make="Kirloskar", specification="4 cyl, water cooled", hsnCode="8408")
alt = mk("Alternator 125 kVA", "GENSET", 310000, category="Alternator", make="Kirloskar")
can = mk("Acoustic canopy CPCB IV+", "GENSET", 180000, category="Canopy")
amf = mk("AMF panel", "GENSET", 95000, category="Panel", make="Accurate", hsnCode="8537")
cab = mk("Power cable 3.5C x 70 sq mm", "BOTH", 850, category="Cable", make="Polycab", uom="Mtr")
ear = mk("Earthing kit", "BOTH", 18000, category="Earthing", uom="Set", imageKey="1/../" + panel)
mod = mk("Mono PERC module 540 Wp", "SOLAR", 14500, category="Module", make="Waaree")
inv = mk("String inverter 30 kW", "SOLAR", 185000, category="Inverter", make="Sungrow")
check("parts created; default UOM and foreign image key dropped", alt["uom"] == "Nos." and ear["imageKey"] is None and eng["hsnCode"] == "8408")
check("same name and make refused (case-insensitive)", part(PRIYA, {"name": "amf PANEL", "make": "ACCURATE", "businessLine": "GENSET"})[0] == 409)
check("same name with another make allowed", part(PRIYA, {"name": "AMF panel", "make": "Other Panels", "businessLine": "GENSET", "unitPrice": 90000})[0] == 200)
check("negative price refused", part(PRIYA, {"name": "Neg", "unitPrice": -1})[0] == 400)
check("bad HSN refused", part(PRIYA, {"name": "BadHsn", "hsnCode": "12ab"})[0] == 400)
check("missing name refused", part(PRIYA, {"name": " "})[0] == 400)
s, gp = call("GET", "/parts", PRIYA, params={"line": "GENSET"})
check("genset filter gives GENSET + BOTH parts", s == 200 and {x["businessLine"] for x in gp} == {"GENSET", "BOTH"} and not any(x["name"] == mod["name"] for x in gp))
check("sales exec can read parts", call("GET", "/parts", AMIT)[0] == 200)
check("sales exec cannot add parts", part(AMIT, {"name": "X"})[0] == 403)
check("no product or quotation rights: parts refused", call("GET", "/parts", REENA)[0] == 403)

print("\n== Parts import (Excel / CSV)")
s, tx = call("GET", "/parts/import/template", PRIYA, params={"format": "xlsx"}, raw=True)
check("Excel template downloads", s == 200 and tx[:2] == b"PK")
s, tc = call("GET", "/parts/import/template", PRIYA, params={"format": "csv"}, raw=True)
check("CSV template downloads", s == 200 and tc.startswith(b"Part name,Category,Make"))
xf = {"file": ("parts.xlsx", tx, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")}
s, rep = call("POST", "/parts/import", PRIYA, params={"commit": "false"}, files=xf)
st = {r["name"]: r["status"] for r in rep["rows"]}
check("xlsx check: 1 new, existing module and cable flagged", s == 200 and rep["total"] == 3 and rep["newCount"] == 1 and st["Power cable 3.5C x 70 sq mm"] == "ERROR" and st["Mono PERC module 540 Wp"] == "ERROR", (s, rep if s != 200 else st))
s, rep = call("POST", "/parts/import", PRIYA, params={"commit": "false", "update": "true"}, files=xf)
check("with update: existing module and cable become UPDATE", s == 200 and rep["updateCount"] == 2 and rep["invalid"] == 0)
check("check-only saved nothing", not any(x["name"] == "AMF panel 125 kVA" for x in call("GET", "/parts", PRIYA)[1]))
bad_csv = ("Part name,Category,Make,Specification,UOM,Unit price,HSN,Line\r\n"
           "Battery 12V 88Ah,Battery,Exide,Starting battery,Nos.,\"9,500\",8507,Genset\r\n"
           ",Panel,X,,Nos.,100,,Genset\r\n"
           "Bad price,Misc,,,Nos.,abc,,Both\r\n"
           "Bad hsn,Misc,,,Nos.,10,12ab,Both\r\n"
           "Bad line,Misc,,,Nos.,10,,Wind\r\n"
           "Battery 12V 88Ah,Battery,Exide,again,Nos.,9600,8507,Genset\r\n"
           "DC cable 4 sq mm,Cable,Polycab,,Mtr,Rs. 45,8544,Solar EPC\r\n").encode()
cf = {"file": ("parts.csv", bad_csv, "text/csv")}
s, rep = call("POST", "/parts/import", PRIYA, params={"commit": "false"}, files=cf)
errs = {r["row"]: " ".join(r["errors"]) for r in rep["rows"] if r["errors"]}
check("csv check: 2 valid, 5 errors with reasons", s == 200 and rep["newCount"] == 2 and rep["invalid"] == 5 and "required" in errs[3]
      and "not a number" in errs[4] and "HSN" in errs[5] and "Line" in errs[6] and "earlier in the file" in errs[7], (rep.get("newCount"), rep.get("invalid"), errs))
s, rep = call("POST", "/parts/import", PRIYA, params={"commit": "true"}, files=cf)
check("csv commit creates only the valid rows", s == 200 and rep["created"] == 2 and rep["updated"] == 0)
pl = {x["name"]: x for x in call("GET", "/parts", PRIYA)[1]}
check("prices with commas / Rs. parsed, line names understood", float(pl["Battery 12V 88Ah"]["unitPrice"]) == 9500 and float(pl["DC cable 4 sq mm"]["unitPrice"]) == 45 and pl["DC cable 4 sq mm"]["businessLine"] == "SOLAR")
s, rep = call("POST", "/parts/import", PRIYA, params={"commit": "true", "update": "true"}, files=xf)
check("xlsx commit with update: 1 created, 2 updated", s == 200 and rep["created"] == 1 and rep["updated"] == 2)
pl = {x["name"]: x for x in call("GET", "/parts", PRIYA)[1]}
check("updated part took the new details", pl["Power cable 3.5C x 70 sq mm"]["specification"] == "Armoured, aluminium" and pl["Power cable 3.5C x 70 sq mm"]["businessLine"] == "BOTH")
check("sales exec cannot import", call("POST", "/parts/import", AMIT, params={"commit": "false"}, files=cf)[0] == 403)
check("wrong file type refused", call("POST", "/parts/import", PRIYA, params={"commit": "false"}, files={"file": ("parts.txt", b"x", "text/plain")})[0] == 400)
check("file without the header refused", call("POST", "/parts/import", PRIYA, params={"commit": "false"}, files={"file": ("p.csv", b"Name,Price\r\nx,1\r\n", "text/csv")})[0] == 400)
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"module": "PARTS", "action": "IMPORT", "size": 10})
check("imports in the audit trail", s == 200 and a["total"] == 2)

print("\n== Products")
prod = lambda token, body: call("POST", "/products", token, body)
gparts = [{"partId": eng["id"], "qty": 1}, {"partId": alt["id"], "qty": 1}, {"partId": can["id"], "qty": 1}, {"partId": amf["id"], "qty": 1},
          {"partId": cab["id"], "qty": 30}, {"partId": None, "qty": 1}, {"partId": ear["id"], "qty": 1}]
s, g1 = prod(PRIYA, {"businessLine": "GENSET", "name": "125 kVA KOEL iGreen DG set", "code": "KG1-125WS", "capacity": 125, "parts": gparts})
check("genset product from master parts (empty row dropped)", s == 200 and len(g1["parts"]) == 6 and [x["sno"] for x in g1["parts"]] == [1, 2, 3, 4, 5, 6], (s, g1 if s != 200 else len(g1["parts"])))
check("product parts show master details", g1["parts"][0]["name"] == "Engine 4R1040TAG2" and g1["parts"][0]["make"] == "Kirloskar" and g1["parts"][4]["uom"] == "Mtr")
check("product total = sum of master prices x qty", abs(g1["total"] - (620000 + 310000 + 180000 + 95000 + 25500 + 18000)) < 0.01, g1.get("total"))
s, s1 = prod(PRIYA, {"businessLine": "SOLAR", "name": "30 kWp rooftop on-grid", "capacity": 30, "parts": [{"partId": mod["id"], "qty": 56}, {"partId": inv["id"], "qty": 1}, {"partId": cab["id"], "qty": 40}]})
check("solar product can use a BOTH part", s == 200 and len(s1["parts"]) == 3)
check("solar-only part refused in a genset product", prod(PRIYA, {"businessLine": "GENSET", "name": "Mixed", "parts": [{"partId": mod["id"], "qty": 1}]})[0] == 400)
check("unknown part refused", prod(PRIYA, {"businessLine": "GENSET", "name": "Ghost", "parts": [{"partId": 999999, "qty": 1}]})[0] == 400)
check("same product name in the same line refused", prod(PRIYA, {"businessLine": "GENSET", "name": "125 KVA koel igreen dg set"})[0] == 409)
check("negative quantity refused", prod(PRIYA, {"businessLine": "GENSET", "name": "Neg", "parts": [{"partId": eng["id"], "qty": -1}]})[0] == 400)
s, up = call("PUT", f"/parts/{amf['id']}", PRIYA, {**{k: amf[k] for k in ("name", "category", "businessLine", "specification", "make", "uom", "hsnCode")}, "unitPrice": 99000})
check("price change in the master", s == 200 and up["usedIn"] == 1)
s, g1b = call("GET", f"/products/{g1['id']}", PRIYA)
check("price change flows into the product total", abs(g1b["total"] - (g1["total"] + 4000)) < 0.01, (g1["total"], g1b.get("total")))
s, pl = call("GET", "/parts", PRIYA)
used = {x["name"] + "|" + (x["make"] or ""): x["usedIn"] for x in pl}
check("used-in counts", used["Power cable 3.5C x 70 sq mm|Polycab"] == 2 and used["Engine 4R1040TAG2|Kirloskar"] == 1)
s, msg = call("DELETE", f"/parts/{cab['id']}", PRIYA)
check("part in use cannot be deleted (names the products)", s == 409 and "125 kVA KOEL iGreen DG set" in msg.get("message", ""), msg)
s, spare = part(PRIYA, {"name": "Spare fuse", "businessLine": "BOTH", "unitPrice": 50})
check("unused part deleted", call("DELETE", f"/parts/{spare['id']}", PRIYA)[0] == 200)
s, cp = call("POST", f"/products/{g1['id']}/clone", PRIYA)
check("duplicate keeps the part links", s == 200 and cp["name"] == "125 kVA KOEL iGreen DG set (copy)" and [x["partId"] for x in cp["parts"]] == [x["partId"] for x in g1["parts"]])
s, cp2 = call("POST", f"/products/{g1['id']}/clone", PRIYA)
check("second duplicate gets (copy 2)", s == 200 and cp2["name"].endswith("(copy 2)"))
s, edt = call("PUT", f"/products/{cp['id']}", PRIYA, {"businessLine": "GENSET", "name": "160 kVA KOEL iGreen DG set", "capacity": 160, "active": False, "parts": [{"partId": eng["id"], "qty": 2}]})
check("edit replaces parts and can deactivate", s == 200 and len(edt["parts"]) == 1 and edt["parts"][0]["qty"] == 2 and edt["active"] is False)
check("manager deletes a product", call("DELETE", f"/products/{cp2['id']}", PRIYA)[0] == 200)
s, gl = call("GET", "/products", PRIYA, params={"line": "GENSET"})
check("product list filtered by line", s == 200 and {x["businessLine"] for x in gl} == {"GENSET"})
check("sales exec can list products", call("GET", "/products", AMIT)[0] == 200)
check("sales exec cannot create products", prod(AMIT, {"businessLine": "GENSET", "name": "X"})[0] == 403)
check("no product or quotation rights: products refused", call("GET", "/products", REENA)[0] == 403)
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"module": "PRODUCTS", "size": 500})
s2, a2 = call("GET", "/admin/activity/audit", ADMIN, params={"module": "PARTS", "size": 500})
check("products under Products, parts under Parts in the audit trail", s == 200 and {x["entityType"] for x in a["items"]} == {"Product"}
      and {x["entityType"] for x in a2["items"]} == {"Part"} and any("99000" in (x["detail"] or "") for x in a2["items"]))

# ---------------------------------------------------------------- 11d. Customer flow (enquiry -> order -> commissioning)
OTHER_T = call("POST", "/auth/register", body={"email": "early@othersolar.local", "password": "Other@2026x", "companyName": "Early Other"})[1]["token"]
print("\n== Customer flow")
import datetime as _dt
td = _dt.date.today(); iso = lambda d: d.isoformat()
enq = lambda token, body: call("POST", "/enquiries", token, body)
s, cmetro = call("POST", "/customers", PRIYA, {"name": "Metro Hospital", "city": "Kothrud", "phone": "9822334455"})
s, e1 = enq(AMIT, {"customerId": cmetro["id"], "businessLine": "GENSET", "title": "125 kVA DG set for hospital backup", "capacity": 125,
                   "source": "Website", "expectedValue": 1500000, "nextFollowUp": iso(td)})
check("sales exec creates an enquiry (owner = self, NEW)", s == 200 and e1["enquiry"]["refNo"] == f"ENQ/{td.year}/1" and e1["enquiry"]["stage"] == "NEW"
      and e1["ownerName"] == "Amit Patil" and e1["events"][0]["kind"] == "CREATED", (s, e1))
E1 = e1["enquiry"]["id"]
check("customer is required", enq(AMIT, {"title": "x"})[0] == 400)
check("requirement is required", enq(AMIT, {"customerId": cmetro["id"], "title": " "})[0] == 400)
check("sales exec cannot assign to someone else", enq(AMIT, {"customerId": cmetro["id"], "title": "x", "ownerId": people["priya@accuratepowertech.local"]["id"]})[0] == 400)
s, e2 = enq(PRIYA, {"customerId": c1["id"], "businessLine": "SOLAR", "title": "50 kWp rooftop", "capacity": 50, "source": "Referral",
                    "expectedValue": 2200000, "ownerId": people["sneha@accuratepowertech.local"]["id"]})
check("manager assigns an enquiry to Sneha", s == 200 and e2["ownerName"] == "Sneha Joshi" and e2["enquiry"]["refNo"] == f"ENQ/{td.year}/2")
E2 = e2["enquiry"]["id"]
check("Amit (OWN) sees only his enquiry", [x["id"] for x in call("GET", "/enquiries", AMIT)[1]] == [E1])
check("Amit cannot open Sneha's enquiry (404)", call("GET", f"/enquiries/{E2}", AMIT)[0] == 404)
check("manager sees both", len(call("GET", "/enquiries", PRIYA)[1]) == 2)
s, d = call("POST", f"/enquiries/{E1}/events", AMIT, {"kind": "CALL", "text": "Spoke to facilities head, site visit Monday", "nextFollowUp": iso(td + _dt.timedelta(days=3))})
check("call logged with next follow-up", s == 200 and d["events"][0]["kind"] == "CALL" and d["enquiry"]["nextFollowUp"] == iso(td + _dt.timedelta(days=3)))
check("empty note refused", call("POST", f"/enquiries/{E1}/events", AMIT, {"kind": "NOTE", "text": ""})[0] == 400)
s, d = call("POST", f"/enquiries/{E1}/stage", AMIT, {"stage": "SITE_VISIT", "note": "Survey done, 2 DG rooms checked"})
check("stage -> site visit", s == 200 and d["enquiry"]["stage"] == "SITE_VISIT" and d["events"][0]["kind"] == "STAGE")
check("future stage date refused", call("POST", f"/enquiries/{E1}/stage", AMIT, {"stage": "NEGOTIATION", "date": iso(td + _dt.timedelta(days=2))})[0] == 400)
s, qe = call("POST", "/quotations", AMIT, {"businessLine": "GENSET", "enquiryId": E1, "clientName": "Metro Hospital", "capacityKw": 125, "gstPercent": 18,
             "items": [{"equipment": "125 kVA DG set", "qty": 1, "unitPrice": 1250000}]})
check("statement linked to the enquiry", s == 200 and qe["enquiryId"] == E1)
check("statement takes the enquiry's customer", qe["customerId"] == cmetro["id"])
s, qp = call("POST", "/quotations", PRIYA, {"clientName": "Picked customer", "customerId": c1["id"]})
check("statement with a picked customer", s == 200 and qp["customerId"] == c1["id"])
s, ql = call("GET", "/quotations", PRIYA)
check("statement list shows the customer code", next(x for x in ql if x["id"] == qp["id"])["customerCode"] == "CUST-0001")
check("customer of another company refused", call("POST", "/quotations", OTHER_T, {"clientName": "x", "customerId": c1["id"]})[0] == 400)
call("DELETE", f"/quotations/{qp['id']}", ADMIN)
check("enquiry rows carry the customer code", next(x for x in call("GET", "/enquiries", PRIYA)[1] if x["id"] == E1)["customerCode"] == cmetro["code"])

s, d = call("GET", f"/enquiries/{E1}", AMIT)
check("a saved draft leaves the enquiry at its stage", d["enquiry"]["stage"] == "SITE_VISIT" and d["quotations"][0]["id"] == qe["id"]
      and d["quotations"][0]["approvalStatus"] == "DRAFT" and any(x["kind"] == "QUOTATION" for x in d["events"]))
# approval: draft -> submitted -> sent back -> submitted again -> approved -> sent
QP = f"/quotations/{qe['id']}"
stage = lambda: call("GET", f"/enquiries/{E1}", AMIT)[1]["enquiry"]["stage"]
move = lambda token, to, **more: call("POST", f"/enquiries/{E1}/stage", token, {"stage": to, **more})
check("new quotation is a draft", qe["approvalStatus"] == "DRAFT" and qe["submittedAt"] is None)
check("approval cannot be skipped: quotation sent, negotiation and order refused (409)", [move(AMIT, x)[0] for x in ("QUOTED", "NEGOTIATION", "ORDER")] == [409] * 3 and stage() == "SITE_VISIT")
check("'Waiting for approval' cannot be chosen by hand, not even by an admin", move(AMIT, "APPROVAL")[0] == 400 and move(ADMIN, "APPROVAL")[0] == 400)
check("a draft cannot be marked as sent (409)", call("POST", QP + "/sent", AMIT)[0] == 409)
check("a draft cannot be approved before it is submitted (409)", call("POST", QP + "/approve", ADMIN, {})[0] == 409)
check("nothing to approve without an item (400)", call("POST", "/quotations", AMIT, {"clientName": "Empty"}, params={"submit": "true"})[0] == 400
      and not any(x["clientName"] == "Empty" for x in call("GET", "/quotations", AMIT)[1]))
s, qs = call("PUT", QP, AMIT, {**qe, "approvalStatus": "APPROVED", "decidedByName": "Amit", "sentAt": "2026-01-01T00:00:00Z"})
check("approval fields sent with the form are ignored", s == 200 and qs["approvalStatus"] == "DRAFT" and qs["decidedByName"] is None and qs["sentAt"] is None, (s, qs))
s, qs = call("PUT", QP, AMIT, qe, params={"submit": "true"})
check("submitted: waiting for approval, enquiry moves there", s == 200 and qs["approvalStatus"] == "PENDING" and qs["submittedByName"] == "Amit Patil" and stage() == "APPROVAL", (s, qs))
row = next(x for x in call("GET", "/quotations", ADMIN)[1] if x["id"] == qe["id"])
check("list shows the approver who submitted it and when", row["approvalStatus"] == "PENDING" and row["submittedByName"] == "Amit Patil" and row["submittedAt"] == qs["submittedAt"], row)
check("maker cannot approve or send back his own (403)", call("POST", QP + "/approve", AMIT, {})[0] == 403 and call("POST", QP + "/send-back", AMIT, {"reason": "x"})[0] == 403)
check("a manager cannot approve until the right is given (403)", call("POST", QP + "/approve", PRIYA, {})[0] == 403)
check("another company cannot approve it (404)", call("POST", QP + "/approve", OTHER_T, {})[0] == 404)
check("waiting: no final PDF, preview opens", call("GET", QP + "/pdf", ADMIN, raw=True)[0] == 409 and call("GET", QP + "/pdf", AMIT, params={"inline": "true"}, raw=True)[0] == 200)
check("sending back needs a reason (400)", call("POST", QP + "/send-back", ADMIN, {"reason": "  "})[0] == 400)
s, qb = call("POST", QP + "/send-back", ADMIN, {"reason": "Price is too low", "submittedAt": qs["submittedAt"]})
check("sent back with the reason", s == 200 and qb["approvalStatus"] == "SENT_BACK" and qb["decisionNote"] == "Price is too low" and qb["decidedByName"], (s, qb))
check("a sent-back quotation cannot be approved before it is submitted again (409)", call("POST", QP + "/approve", ADMIN, {})[0] == 409)
s, q5 = call("PUT", QP, AMIT, qe, params={"submit": "true"})
check("submitted again with the same number", s == 200 and q5["approvalStatus"] == "PENDING" and q5["refNo"] == qe["refNo"] and q5["decisionNote"] is None)
check("approving the older version is refused (409)", call("POST", QP + "/approve", ADMIN, {"submittedAt": qs["submittedAt"]})[0] == 409)
s, qw = call("PUT", QP, AMIT, qe)
check("changing a waiting quotation takes it back to draft", s == 200 and qw["approvalStatus"] == "DRAFT" and call("POST", QP + "/approve", ADMIN, {"submittedAt": q5["submittedAt"]})[0] == 409)
s, q5 = call("PUT", QP, AMIT, qe, params={"submit": "true"})
s, qa = call("POST", QP + "/approve", ADMIN, {"submittedAt": q5["submittedAt"]})
check("admin approves", s == 200 and qa["approvalStatus"] == "APPROVED" and qa["decidedByName"] and qa["sentAt"] is None and stage() == "APPROVAL", (s, qa))
check("approved: the maker can download the PDF", call("GET", QP + "/pdf", AMIT, raw=True)[1][:4] == b"%PDF")
s, qx = call("PUT", QP, AMIT, qe)
check("editing an approved quotation needs approval again", s == 200 and qx["approvalStatus"] == "DRAFT" and qx["decidedByName"] is None
      and call("GET", QP + "/pdf", AMIT, raw=True)[0] == 409)
s, dup = call("POST", QP + "/clone", AMIT)
check("a duplicate starts as a draft", s == 200 and dup["approvalStatus"] == "DRAFT" and dup["submittedAt"] is None)
call("DELETE", f"/quotations/{dup['id']}", ADMIN)
grant_priya = f"/admin/users/{people['priya@accuratepowertech.local']['id']}/permissions"
base = call("GET", grant_priya.rsplit("/", 1)[0], ADMIN)[1]["permissions"]
check("managers do not get the approve right by themselves", "QUOTATIONS:APPROVE" not in base)
call("PUT", QP, AMIT, qe, params={"submit": "true"})
s, _ = call("PUT", grant_priya, ADMIN, {"rights": base + ["QUOTATIONS:APPROVE"]})
s2, qa = call("POST", QP + "/approve", PRIYA, {})
check("a manager given the approve right can approve", s == 200 and s2 == 200 and qa["decidedByName"] == "Priya Kulkarni", (s, s2, qa))
call("PUT", grant_priya, ADMIN, {"rights": base})
s, qa = call("POST", QP + "/sent", AMIT)
check("marked as sent: the enquiry moves to 'Quotation sent'", s == 200 and qa["sentAt"] and stage() == "QUOTED", (s, qa))
check("marking it twice keeps the first date", call("POST", QP + "/sent", AMIT)[1]["sentAt"] == qa["sentAt"])
s, d = call("GET", f"/enquiries/{E1}", AMIT)
check("timeline shows every approval step", [x["text"].split(" ", 1)[1] for x in reversed(d["events"]) if x["kind"] in ("APPROVAL", "SENT_BACK")] == ["sent for approval", "sent back: Price is too low",
      "sent for approval again", "sent for approval again", "approved", "sent for approval again", "approved"], [x["text"] for x in d["events"]])
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"module": "QUOTATIONS", "q": qe["refNo"], "size": 200})
check("approval steps are in the audit trail", {"SUBMIT", "SEND_BACK", "APPROVE", "SENT"} <= {x["action"] for x in a["items"]})
s, own = call("POST", "/quotations", ADMIN, {"clientName": "Made by admin", "items": [{"equipment": "Panel", "qty": 1, "unitPrice": 10}]}, params={"submit": "true"})
check("an admin's own quotation is approved at once", s == 200 and own["approvalStatus"] == "APPROVED" and own["decidedByName"] == own["submittedByName"], (s, own))
call("DELETE", f"/quotations/{own['id']}", ADMIN)
check("statement cannot be linked to an enquiry you cannot see", call("POST", "/quotations", AMIT, {"clientName": "x", "enquiryId": E2})[0] == 404)
check("lost needs a reason", call("POST", f"/enquiries/{E2}/stage", PRIYA, {"stage": "LOST"})[0] == 400)
s, d = call("POST", f"/enquiries/{E2}/stage", PRIYA, {"stage": "LOST", "lostReason": "Price higher than competitor"})
check("enquiry lost with reason", s == 200 and d["enquiry"]["stage"] == "LOST" and d["enquiry"]["lostReason"] == "Price higher than competitor")
s, d = call("POST", f"/enquiries/{E1}/stage", AMIT, {"stage": "ORDER", "orderNo": "PO-MH-778", "orderValue": 1475000})
check("order received (number, value, date, follow-up cleared)", s == 200 and d["enquiry"]["orderNo"] == "PO-MH-778" and d["enquiry"]["orderDate"] == iso(td) and d["enquiry"]["nextFollowUp"] is None)
for st, field in (("DELIVERED", "deliveryDate"), ("INSTALLED", "installationDate")):
    s, d = call("POST", f"/enquiries/{E1}/stage", AMIT, {"stage": st})
    check(f"stage -> {st.lower()} sets its date", s == 200 and d["enquiry"][field] == iso(td))
wty = iso(td + _dt.timedelta(days=730)); amc = iso(td + _dt.timedelta(days=1825))
s, d = call("POST", f"/enquiries/{E1}/stage", AMIT, {"stage": "COMMISSIONED", "warrantyUntil": wty, "amcUntil": amc})
check("commissioned with warranty and AMC dates", s == 200 and d["enquiry"]["commissioningDate"] == iso(td) and d["enquiry"]["warrantyUntil"] == wty and d["enquiry"]["amcUntil"] == amc)
check("timeline has every step", [x["stage"] for x in d["events"] if x["kind"] == "STAGE"] == ["COMMISSIONED", "INSTALLED", "DELIVERED", "ORDER", "QUOTED", "APPROVAL", "SITE_VISIT"])
s, stt = call("GET", "/enquiries/stats", PRIYA)
check("pipeline stats", s == 200 and stt["byStage"]["COMMISSIONED"] == 1 and stt["byStage"]["LOST"] == 1 and stt["wonThisYear"] == 1
      and abs(stt["wonValueThisYear"] - 1475000) < 0.01 and stt["lostThisYear"] == 1, stt)
s, e3 = enq(PRIYA, {"customerId": c1["id"], "title": "Follow-up due today", "nextFollowUp": iso(td - _dt.timedelta(days=1)), "expectedValue": 100000})
s, stt = call("GET", "/enquiries/stats", PRIYA)
check("overdue follow-up listed, open value counted", [x["id"] for x in stt["followUps"]] == [e3["enquiry"]["id"]] and abs(stt["openValue"] - 100000) < 0.01)
s, fl = call("GET", "/enquiries", PRIYA, params={"stage": "LOST"})
check("list filter by stage", [x["id"] for x in fl] == [E2])
s, h = call("GET", f"/customers/{cmetro['id']}/history", PRIYA)
check("customer history: enquiry, its statement and the older same-name statement", s == 200 and h["enquiryIds"] == [E1]
      and [x["id"] for x in h["statements"]] == [qe["id"], q4["id"]] and h["statements"][1]["enquiryId"] is None, h if s == 200 else s)
check("customer with enquiries cannot be deleted", call("DELETE", f"/customers/{cmetro['id']}", PRIYA)[0] == 409)
check("no ENQUIRIES rights: enquiries refused", call("GET", "/enquiries", REENA)[0] == 403)
s, cr = call("POST", "/admin/roles", ADMIN, {"name": "Customers only", "quotationScope": "ALL", "rights": ["CUSTOMERS:VIEW"]})
s, cu = call("POST", "/admin/users", ADMIN, {"name": "Chetan Rao", "email": "chetan@accuratepowertech.local", "mobile": "9811100088", "roleId": cr["id"]})
CHETAN = first_login("chetan@accuratepowertech.local", cu["tempPassword"], "Welcome@2026")
check("Customers right alone: customers yes, enquiries no", call("GET", "/customers", CHETAN)[0] == 200 and call("GET", "/enquiries", CHETAN)[0] == 403)
s, pr = call("POST", "/admin/roles", ADMIN, {"name": "Products only", "quotationScope": "ALL", "rights": ["PRODUCTS:VIEW", "PRODUCTS:CREATE"]})
s, pu = call("POST", "/admin/users", ADMIN, {"name": "Pooja Nair", "email": "pooja@accuratepowertech.local", "mobile": "9811100089", "roleId": pr["id"]})
POOJA = first_login("pooja@accuratepowertech.local", pu["tempPassword"], "Welcome@2026")
check("Products rights alone: can read parts for products but not add parts", call("GET", "/parts", POOJA)[0] == 200 and call("POST", "/parts", POOJA, {"name": "x"})[0] == 403)
check("sales exec cannot delete an enquiry", call("DELETE", f"/enquiries/{E1}", AMIT)[0] == 403)
# site photos of an enquiry (site visit / survey)
pic = lambda token, eid, data=None, name="site.png": call("POST", f"/enquiries/{eid}/photos", token, files={"file": (name, data or png((90, 140, 60)), "image/png")})
s, d = pic(AMIT, E1)
check("site photo added to the enquiry", s == 200 and len(d["photos"]) == 1 and d["photos"][0]["userName"] == "Amit Patil", (s, d))
s, d = pic(AMIT, E1, png((10, 20, 30)))
check("several site photos, oldest first", s == 200 and len(d["photos"]) == 2 and d["photos"][0]["id"] < d["photos"][1]["id"])
PH = d["photos"]
s, img = call("GET", "/files", PRIYA, params={"key": PH[0]["imageKey"]}, raw=True)
check("site photo opens as a JPEG", s == 200 and img[:2] == b"\xff\xd8")
check("site photo of another company refused", call("GET", "/files", OTHER_T, params={"key": PH[0]["imageKey"]}, raw=True)[0] == 403)
check("site photo must be an image", pic(AMIT, E1, b"not a picture", "notes.txt")[0] == 400)
check("no site photo on an enquiry you cannot see", pic(AMIT, E2)[0] == 404)
check("no ENQUIRIES rights: site photo refused", pic(REENA, E1)[0] == 403)
check("another company cannot add a site photo", pic(OTHER_T, E1)[0] in (403, 404))
check("photo of one enquiry cannot be removed through another", call("DELETE", f"/enquiries/{E2}/photos/{PH[0]['id']}", PRIYA)[0] == 404)
s, d = call("DELETE", f"/enquiries/{E1}/photos/{PH[0]['id']}", AMIT)
check("site photo removed", s == 200 and [x["id"] for x in d["photos"]] == [PH[1]["id"]])
check("removed site photo is gone from storage", call("GET", "/files", PRIYA, params={"key": PH[0]["imageKey"]}, raw=True)[0] == 404)
s, e4 = enq(PRIYA, {"customerId": c1["id"], "title": "Temporary"})
s, q4 = call("POST", "/quotations", PRIYA, {"clientName": "Shree Sai Industries", "enquiryId": e4["enquiry"]["id"]})
check("deleting an enquiry keeps its statement, unlinked", call("DELETE", f"/enquiries/{e4['enquiry']['id']}", PRIYA)[0] == 200
      and call("GET", f"/quotations/{q4['id']}", PRIYA)[1]["enquiryId"] is None)
call("DELETE", f"/quotations/{q4['id']}", ADMIN)
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"q": "ENQ/", "size": 200})
check("enquiry changes in the audit trail", s == 200 and a["total"] >= 8)

# ---------------------------------------------------------------- 11e. Proforma and tax invoices
print("\n== Proforma / tax invoice")
import os as _os
comp = call("GET", "/company", ADMIN)[1]
check("bad company GSTIN refused", call("PUT", "/company", ADMIN, {**comp, "gstin": "123"})[0] == 400)
s, comp2 = call("PUT", "/company", ADMIN, {**comp, "gstin": "27aabca1234b1z5"})
check("company GSTIN saved (upper-cased)", s == 200 and comp2["gstin"] == "27AABCA1234B1Z5")
call("PUT", f"/customers/{cmetro['id']}", PRIYA, {"code": cmetro["code"], "name": "Metro Hospital", "city": "Kothrud", "phone": "9822334455", "gstin": "29AAACM1234C1Z2", "address": "Karve Road, Kothrud, Pune"})
s, q = call("GET", f"/quotations/{qe['id']}", PRIYA)
q["items"][0]["hsn"] = "8502"
s, q = call("PUT", f"/quotations/{qe['id']}", PRIYA, q)
check("HSN stored on an item", s == 200 and q["items"][0]["hsn"] == "8502")
check("no proforma from a quotation that is not approved (409)", call("POST", f"/quotations/{qe['id']}/convert", PRIYA, params={"type": "PROFORMA"})[0] == 409)
okay(qe["id"])
s, pi = call("POST", f"/quotations/{qe['id']}/convert", PRIYA, params={"type": "PROFORMA"})
check("proforma created from the quotation", s == 200 and pi["docType"] == "PROFORMA" and pi["refNo"] == f"PI/{td.year}/1" and pi["sourceId"] == qe["id"]
      and pi["customerId"] == cmetro["id"] and pi["enquiryId"] == E1 and pi["items"][0]["hsn"] == "8502" and abs(pi["total"] - qe["total"]) < 0.01, (s, pi if s != 200 else pi["refNo"]))
check("proforma uses the proforma template (no cover, bank details)", not pi["showCover"] and not pi["showLetter"] and any(x["title"] == "Bank details" for x in pi["sections"]))
check("buyer's PO number taken from the enquiry order", pi["poNo"] == "PO-MH-778")
s, inv = call("POST", f"/quotations/{pi['id']}/convert", PRIYA, params={"type": "INVOICE"})
check("tax invoice created from the proforma", s == 200 and inv["docType"] == "INVOICE" and inv["refNo"] == f"INV/{td.year}/1" and inv["sourceId"] == pi["id"])
check("a tax invoice cannot be converted again", call("POST", f"/quotations/{inv['id']}/convert", PRIYA, params={"type": "PROFORMA"})[0] == 400)
check("convert to quotation refused", call("POST", f"/quotations/{qe['id']}/convert", PRIYA, params={"type": "QUOTATION"})[0] == 400)
check("quotation numbering unaffected", call("POST", f"/quotations/{qe['id']}/clone", PRIYA)[1]["refNo"].startswith(f"QTN/{td.year}/"))
s, lst = call("GET", "/quotations", PRIYA)
types = {x["refNo"]: x["docType"] for x in lst}
check("list carries the document type", types.get(pi["refNo"]) == "PROFORMA" and types.get(inv["refNo"]) == "INVOICE")
s, d = call("GET", f"/enquiries/{E1}", PRIYA)
check("enquiry shows its documents with types and timeline entries", {x["docType"] for x in d["quotations"]} >= {"QUOTATION", "PROFORMA", "INVOICE"}
      and any("Tax invoice" in x["text"] for x in d["events"]))
for doc, name in ((pi, "proforma"), (inv, "invoice")):
    s, pdf = call("GET", f"/quotations/{doc['id']}/pdf", PRIYA, raw=True)
    check(f"{name} PDF generated", s == 200 and pdf[:4] == b"%PDF")
    out = _os.environ.get("E2E_PDF_DIR")
    if out: open(f"{out}/{name}.pdf", "wb").write(pdf)

# ---------------------------------------------------------------- rental phase 1
print("\n== Genset fleet")
def grant(email, keys):
    uid = people[email]["id"]
    det = call("GET", f"/admin/users/{uid}", ADMIN)[1]
    return call("PUT", f"/admin/users/{uid}/permissions", ADMIN, {"rights": sorted(set(det["permissions"]) | set(keys))})
mep = set(call("GET", "/me", PRIYA)[1]["permissions"])
check("Manager of a new company gets no fleet or rental rights", not any(k.startswith(("FLEET:", "RENTALS:")) for k in mep), sorted(mep))
mea = set(call("GET", "/me", AMIT)[1]["permissions"])
check("Sales exec (products and enquiries rights) has no fleet or rental rights", "PRODUCTS:VIEW" in mea and "ENQUIRIES:VIEW" in mea
      and not any(k.startswith(("FLEET:", "RENTALS:")) for k in mea))
check("no FLEET right: list refused (403)", call("GET", "/gensets", AMIT)[0] == 403)
check("no FLEET right: create refused (403)", call("POST", "/gensets", AMIT, {"code": "X", "kva": 10})[0] == 403)
s, dg1 = call("POST", "/gensets", ADMIN, {"code": "DG-001", "serialNo": "KOEL-77881", "make": "Kirloskar", "model": "KG1-125WS", "kva": 125, "phase": "THREE",
                                           "tankLitres": 180, "yearOfManufacture": 2023, "location": "Bhosari yard"})
check("admin adds a genset, status AVAILABLE", s == 200 and dg1["status"] == "AVAILABLE" and dg1["code"] == "DG-001" and dg1["active"] is True, (s, dg1))
check("duplicate code refused (case-insensitive)", call("POST", "/gensets", ADMIN, {"code": "dg-001", "kva": 62.5})[0] == 400)
check("duplicate serial number refused", call("POST", "/gensets", ADMIN, {"code": "DG-00X", "serialNo": "koel-77881", "kva": 62.5})[0] == 400)
check("blank code refused", call("POST", "/gensets", ADMIN, {"code": " ", "kva": 62.5})[0] == 400)
check("kVA of zero refused", call("POST", "/gensets", ADMIN, {"code": "DG-00Y", "kva": 0})[0] == 400)
check("unknown phase refused", call("POST", "/gensets", ADMIN, {"code": "DG-00Y", "kva": 10, "phase": "FOUR"})[0] == 400)
s, up = call("PUT", f"/gensets/{dg1['id']}", ADMIN, {**dg1, "location": "Chakan yard", "status": "ON_RENT", "hourMeter": 999})
check("edit keeps status and hour meter", s == 200 and up["location"] == "Chakan yard" and up["status"] == "AVAILABLE" and not up.get("hourMeter"), (s, up))
s, st = call("POST", f"/gensets/{dg1['id']}/status", ADMIN, {"status": "IN_SERVICE"})
check("status set to IN_SERVICE by hand", s == 200 and st["status"] == "IN_SERVICE", (s, st))
check("status ON_RENT by hand refused (409)", call("POST", f"/gensets/{dg1['id']}/status", ADMIN, {"status": "ON_RENT"})[0] == 409)
check("status RESERVED by hand refused (409)", call("POST", f"/gensets/{dg1['id']}/status", ADMIN, {"status": "RESERVED"})[0] == 409)
check("unknown status refused (400)", call("POST", f"/gensets/{dg1['id']}/status", ADMIN, {"status": "LOST"})[0] == 400)
s, cnt = call("GET", "/gensets/counts", ADMIN)
check("counts by status", s == 200 and cnt["IN_SERVICE"] == 1 and cnt["AVAILABLE"] == 0 and set(cnt) == {"AVAILABLE", "RESERVED", "ON_RENT", "IN_SERVICE", "BREAKDOWN"}, cnt)
s, lst = call("GET", "/gensets", ADMIN, params={"status": "IN_SERVICE", "q": "kirlos"})
check("list filters by status and text", s == 200 and [g["code"] for g in lst] == ["DG-001"] and call("GET", "/gensets", ADMIN, params={"status": "BREAKDOWN"})[1] == [])
s, gd = call("GET", f"/gensets/{dg1['id']}", ADMIN)
check("detail shows the genset and no contracts yet", s == 200 and gd["genset"]["code"] == "DG-001" and gd["currentContract"] is None and gd["pastContracts"] == [], (s, gd))
check("another company cannot open our genset (404)", call("GET", f"/gensets/{dg1['id']}", OTHER_T)[0] == 404)
check("another company cannot edit our genset (404)", call("PUT", f"/gensets/{dg1['id']}", OTHER_T, {"code": "HACK", "kva": 1})[0] == 404)
check("another company may reuse the code", call("POST", "/gensets", OTHER_T, {"code": "DG-001", "kva": 30})[0] == 200)
s, g = grant("priya@accuratepowertech.local", ["FLEET:VIEW"])
check("FLEET:VIEW granted: can list, cannot create", s == 200 and call("GET", "/gensets", PRIYA)[0] == 200 and call("POST", "/gensets", PRIYA, {"code": "P", "kva": 5})[0] == 403)
s, tmpg = call("POST", "/gensets", ADMIN, {"code": "DG-TMP", "kva": 15, "phase": "SINGLE"})
check("delete an unused genset", s == 200 and call("DELETE", f"/gensets/{tmpg['id']}", ADMIN)[0] == 200 and call("GET", f"/gensets/{tmpg['id']}", ADMIN)[0] == 404)
call("POST", f"/gensets/{dg1['id']}/status", ADMIN, {"status": "AVAILABLE"})
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"size": 200})
check("fleet changes are in the activity log", s == 200 and any(x["entityType"] == "Genset" and x["action"] == "CREATE" for x in a["items"])
      and any(x["entityType"] == "Genset" and x["action"] == "STATUS" for x in a["items"]))

print("\n== Genset fleet import")
s, gx = call("GET", "/gensets/import/template", ADMIN, params={"format": "xlsx"}, raw=True)
check("fleet Excel template downloads", s == 200 and gx[:2] == b"PK")
s, gc = call("GET", "/gensets/import/template", ADMIN, params={"format": "csv"}, raw=True)
check("fleet CSV template has the agreed headers", s == 200 and gc.decode().splitlines()[0] == "Code,Serial number,Make,Model,kVA,Phase,Tank litres,Year,Hour meter,Location,Notes", gc[:120] if s == 200 else s)
fleet_csv = ("Code,Serial number,Make,Model,kVA,Phase,Tank litres,Year,Hour meter,Location,Notes\r\n"
             "DG-010,SN-010,Kirloskar,KG1-62.5,62.5,three,120,2022,1540.5,Bhosari yard,\r\n"
             "DG-011,SN-011,Cummins,C125D5,125,3,200,2021,\"3,210\",Bhosari yard,New battery\r\n"
             "DG-012,,Mahindra,15kVA,15,single,,,,,\r\n"
             "dg-010,SN-099,Kirloskar,dup,62.5,,,,,,\r\n"
             "DG-013,SN-013,Kirloskar,nokva,,,,,,,\r\n"
             "DG-014,SN-014,Kirloskar,badkva,abc,,,,,,\r\n"
             "DG-015,SN-015,Kirloskar,badphase,30,two,,,,,\r\n"
             "DG-016,SN-016,Kirloskar,badmeter,30,,,,-5,,\r\n"
             "DG-017,sn-010,Kirloskar,dupserial,30,,,,,,\r\n").encode()
ff = {"file": ("fleet.csv", fleet_csv, "text/csv")}
s, rep = call("POST", "/gensets/import", ADMIN, params={"commit": "false"}, files=ff)
why = {r["row"]: (r["reason"] or "") for r in rep["rows"]} if s == 200 else {}
check("fleet check: 3 new, 6 refused with reasons", s == 200 and rep["total"] == 9 and rep["newCount"] == 3 and rep["invalid"] == 6 and rep["committed"] is False
      and "earlier in the file" in why[5] and "kVA" in why[6] and "not a number" in why[7] and "Phase" in why[8] and "Hour meter" in why[9] and "Serial" in why[10], (s, rep if s != 200 else why))
check("fleet check saved nothing", not any(g["code"] == "DG-010" for g in call("GET", "/gensets", ADMIN)[1]))
s, rep = call("POST", "/gensets/import", ADMIN, params={"commit": "true"}, files=ff)
fl = {g["code"]: g for g in call("GET", "/gensets", ADMIN)[1]}
check("fleet commit creates only the good rows", s == 200 and rep["created"] == 3 and rep["updated"] == 0 and {"DG-010", "DG-011", "DG-012"} <= set(fl) and "DG-013" not in fl)
check("imported values parsed (phase words, meter with comma, new units AVAILABLE)", fl["DG-011"]["phase"] == "THREE" and float(fl["DG-011"]["hourMeter"]) == 3210
      and fl["DG-012"]["phase"] == "SINGLE" and fl["DG-010"]["status"] == "AVAILABLE" and float(fl["DG-010"]["kva"]) == 62.5, fl.get("DG-011"))
call("POST", f"/gensets/{fl['DG-010']['id']}/status", ADMIN, {"status": "IN_SERVICE"})
again = ("Code,Serial number,Make,Model,kVA,Phase,Tank litres,Year,Hour meter,Location,Notes\r\n"
         "DG-010,SN-010,KOEL,KG1-62.5,62.5,three,120,2022,1600,Chakan yard,\r\n").encode()
s, rep = call("POST", "/gensets/import", ADMIN, params={"commit": "true"}, files={"file": ("fleet.csv", again, "text/csv")})
g10 = call("GET", f"/gensets/{fl['DG-010']['id']}", ADMIN)[1]["genset"]
check("re-import updates details and never the status", s == 200 and rep["updated"] == 1 and rep["created"] == 0 and rep["rows"][0]["status"] == "UPDATE"
      and g10["make"] == "KOEL" and g10["location"] == "Chakan yard" and g10["status"] == "IN_SERVICE", (s, g10))
call("POST", f"/gensets/{fl['DG-010']['id']}/status", ADMIN, {"status": "AVAILABLE"})
check("fleet import needs FLEET:CREATE", call("POST", "/gensets/import", PRIYA, params={"commit": "false"}, files=ff)[0] == 403)
check("fleet import: wrong file type refused", call("POST", "/gensets/import", ADMIN, params={"commit": "false"}, files={"file": ("f.txt", b"x", "text/plain")})[0] == 400)
check("fleet import: file without the header refused", call("POST", "/gensets/import", ADMIN, params={"commit": "false"}, files={"file": ("f.csv", b"Name,Size\r\nx,1\r\n", "text/csv")})[0] == 400)
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"module": "FLEET", "action": "IMPORT", "size": 10})
check("fleet imports in the activity log", s == 200 and a["total"] == 2)

print("\n== Rental quotation")
gsec = call("GET", "/quotations/template", PRIYA, params={"line": "GENSET"})[1]
rq_body = {"businessLine": "GENSET", "clientName": "Metro Hospital", "customerId": cmetro["id"], "projectLocation": "Kothrud", "capacityKw": 125, "gstPercent": 18,
           "sections": gsec, "rental": True, "rentAmount": 85000, "rentalPeriod": 6, "hoursIncluded": 300, "extraHourRate": 250, "depositAmount": 170000,
           "items": [{"equipment": "Transport to site and back", "uom": "Trip", "qty": 2, "unitPrice": 12000}]}
s, rq = call("POST", "/quotations", PRIYA, rq_body)
check("rental quotation saved, defaults filled", s == 200 and rq["rental"] is True and rq["rentBasis"] == "MONTH" and rq["fuelBy"] == "CUSTOMER"
      and rq["rentalQuantity"] == 1 and float(rq["rentAmount"]) == 85000 and abs(rq["total"] - 28320) < 0.01, (s, rq))
check("rental on a solar quotation refused", call("POST", "/quotations", PRIYA, {**rq_body, "businessLine": "SOLAR"})[0] == 400)
check("rental on a proforma refused", call("POST", "/quotations", PRIYA, {**rq_body, "docType": "PROFORMA"})[0] == 400)
check("rental without rent refused", call("POST", "/quotations", PRIYA, {**rq_body, "rentAmount": None})[0] == 400)
check("rental with zero rent refused", call("POST", "/quotations", PRIYA, {**rq_body, "rentAmount": 0})[0] == 400)
check("rental quantity 0 refused", call("POST", "/quotations", PRIYA, {**rq_body, "rentalQuantity": 0})[0] == 400)
check("rental quantity 51 refused", call("POST", "/quotations", PRIYA, {**rq_body, "rentalQuantity": 51})[0] == 400)
check("unknown rent basis refused", call("POST", "/quotations", PRIYA, {**rq_body, "rentBasis": "WEEK"})[0] == 400)
check("unknown diesel choice refused", call("POST", "/quotations", PRIYA, {**rq_body, "fuelBy": "NOBODY"})[0] == 400)
check("negative extra-hour rate refused", call("POST", "/quotations", PRIYA, {**rq_body, "extraHourRate": -1})[0] == 400)
s, rq2 = call("PUT", f"/quotations/{rq['id']}", PRIYA, {**rq, "rentBasis": "DAY", "rentAmount": 4500, "fuelBy": "OWNER", "rentalQuantity": 2})
check("rental terms edited", s == 200 and rq2["rentBasis"] == "DAY" and float(rq2["rentAmount"]) == 4500 and rq2["fuelBy"] == "OWNER" and rq2["rentalQuantity"] == 2, (s, rq2))
lst = {x["id"]: x for x in call("GET", "/quotations", PRIYA)[1]}
check("statement list marks rental quotations", lst[rq["id"]].get("rental") is True and lst[gq["id"]].get("rental") is False, (lst[rq["id"]], lst[gq["id"]]))
check("rental quotation cannot become a proforma (409)", call("POST", f"/quotations/{rq['id']}/convert", PRIYA, params={"type": "PROFORMA"})[0] == 409)
check("rental quotation cannot become an invoice (409)", call("POST", f"/quotations/{rq['id']}/convert", PRIYA, params={"type": "INVOICE"})[0] == 409)
s, rcl = call("POST", f"/quotations/{rq['id']}/clone", PRIYA)
check("duplicate keeps the rental terms", s == 200 and rcl["rental"] is True and rcl["rentBasis"] == "DAY" and float(rcl["rentAmount"]) == 4500 and rcl["rentalQuantity"] == 2)
call("DELETE", f"/quotations/{rcl['id']}", ADMIN)
okay(rq["id"])
s, rpdf = call("GET", f"/quotations/{rq['id']}/pdf", PRIYA, raw=True)
check("rental quotation PDF generated", s == 200 and rpdf[:4] == b"%PDF")
s, off = call("PUT", f"/quotations/{rq['id']}", PRIYA, {**rq2, "rental": False})
check("switching rental off clears the terms", s == 200 and off["rental"] is False and off["rentAmount"] is None and off["rentBasis"] is None and off["rentalQuantity"] is None, (s, off))
s, rq = call("PUT", f"/quotations/{rq['id']}", PRIYA, {**rq2, "rentBasis": "MONTH", "rentAmount": 85000, "fuelBy": "CUSTOMER", "rentalQuantity": 2})
s, old = call("GET", f"/quotations/{gq['id']}", ADMIN)
check("sale genset quotation made earlier is not rental", s == 200 and old["rental"] is False and old["rentAmount"] is None)
s, old2 = call("PUT", f"/quotations/{gq['id']}", ADMIN, old)
check("sale quotation still saves with the same total", s == 200 and abs(old2["total"] - 1711000) < 0.01 and old2["rental"] is False)
okay(gq["id"])
s, opi = call("POST", f"/quotations/{gq['id']}/convert", ADMIN, params={"type": "PROFORMA"})
check("sale quotation still converts to a proforma", s == 200 and opi["docType"] == "PROFORMA" and opi["rental"] is False)
check("sale quotation still prints", call("GET", f"/quotations/{gq['id']}/pdf", ADMIN, raw=True)[1][:4] == b"%PDF")
call("DELETE", f"/quotations/{opi['id']}", ADMIN)

print("\n== Rental contracts")
import threading
rent = lambda token, body: call("POST", "/rentals", token, body)
fin = lambda t, bid, body=None: call("POST", f"/billing/bills/{bid}/finalise", t, body or {})
def finall(cid):
    """Finalises every draft bill of the contract in order (as administrator, with a later reading where the month end has none)."""
    for b in call("GET", "/billing/bills", ADMIN, params={"contractId": cid})[1]:
        if b["status"] != "DRAFT": continue
        v = call("GET", f"/billing/bills/{b['id']}", ADMIN)[1]
        for l in v["lines"]:
            if float(l["amount"]) == 0: call("DELETE", f"/billing/bills/{b['id']}/lines/{l['id']}", ADMIN)
        r = fin(ADMIN, b["id"])
        if r[0] != 200: r = fin(ADMIN, b["id"], {"lateReadingReason": "No month-end reading was taken"})
        if r[0] != 200: print("   finall failed", cid, b["periodFrom"], r); return False
    return True
gid = {g["code"]: g["id"] for g in call("GET", "/gensets", ADMIN)[1]}
gstat = lambda code: call("GET", f"/gensets/{gid[code]}", ADMIN)[1]["genset"]["status"]
rbase = {"customerId": cmetro["id"], "siteAddress": "Metro Hospital, Kothrud, Pune", "siteContact": "Mr. Kale", "sitePhone": "9822334455",
         "startDate": iso(td), "expectedEndDate": iso(td + _dt.timedelta(days=90)), "rentBasis": "MONTH", "rentAmount": 85000, "hoursIncluded": 300,
         "extraHourRate": 250, "fuelBy": "CUSTOMER", "depositRequired": 100000, "transportCharge": 12000}
check("no RENTALS right: list refused (403)", call("GET", "/rentals", SNEHA)[0] == 403)
check("no RENTALS right: create refused (403)", rent(SNEHA, rbase)[0] == 403)
s, r1 = rent(ADMIN, rbase)
R1 = r1["contract"]["id"] if s == 200 else None
check("draft contract created with RNT number", s == 200 and r1["contract"]["refNo"] == f"RNT/{td.year}/1" and r1["contract"]["status"] == "DRAFT"
      and r1["customer"]["name"] == "Metro Hospital" and r1["genset"] is None and set(r1["actions"]) == {"CONFIRM", "CANCEL"} and float(r1["depositHeld"]) == 0, (s, r1))
check("customer is required", rent(ADMIN, {**rbase, "customerId": None})[0] == 400)
check("rent amount is required", rent(ADMIN, {**rbase, "rentAmount": None})[0] == 400)
check("unknown rent basis refused", rent(ADMIN, {**rbase, "rentBasis": "YEAR"})[0] == 400)
check("negative deposit refused", rent(ADMIN, {**rbase, "depositRequired": -1})[0] == 400)
check("end date before start date refused", rent(ADMIN, {**rbase, "expectedEndDate": iso(td - _dt.timedelta(days=1))})[0] == 400)
check("customer of another company refused (404)", rent(OTHER_T, rbase)[0] == 404)
og = call("GET", "/gensets", OTHER_T)[1][0]["id"]
check("genset of another company refused (404)", rent(ADMIN, {**rbase, "gensetId": og})[0] == 404)
check("quotation of another company refused (404)", rent(OTHER_T, {"quotationId": rq["id"]})[0] == 404)
check("another company cannot open our contract (404)", call("GET", f"/rentals/{R1}", OTHER_T)[0] == 404)
check("another company cannot confirm our contract (404)", call("POST", f"/rentals/{R1}/confirm", OTHER_T)[0] == 404)
check("confirm without a genset refused (409)", call("POST", f"/rentals/{R1}/confirm", ADMIN)[0] == 409)
s, r1 = call("PUT", f"/rentals/{R1}", ADMIN, {**rbase, "gensetId": gid["DG-011"]})
check("genset chosen on the draft, still not held", s == 200 and r1["genset"]["code"] == "DG-011" and gstat("DG-011") == "AVAILABLE", (s, r1))
s, r1 = call("POST", f"/rentals/{R1}/confirm", ADMIN)
check("confirm reserves the genset", s == 200 and r1["contract"]["status"] == "CONFIRMED" and gstat("DG-011") == "RESERVED" and set(r1["actions"]) == {"SWAP", "CANCEL", "DISPATCH"}, (s, r1))
check("reserved genset cannot be changed by hand (409)", call("POST", f"/gensets/{gid['DG-011']}/status", ADMIN, {"status": "IN_SERVICE"})[0] == 409)
check("reserved genset cannot be deleted (409)", call("DELETE", f"/gensets/{gid['DG-011']}", ADMIN)[0] == 409)
s, r2 = rent(ADMIN, {**rbase, "gensetId": gid["DG-011"]})
R2 = r2["contract"]["id"]
s, x = call("POST", f"/rentals/{R2}/confirm", ADMIN)
check("second contract cannot reserve the same genset (409)", s == 409 and "reserved" in x.get("message", "").lower(), (s, x))
call("POST", f"/gensets/{gid['DG-012']}/status", ADMIN, {"status": "BREAKDOWN"})
s, _ = call("PUT", f"/rentals/{R2}", ADMIN, {**rbase, "gensetId": gid["DG-012"]})
check("a genset in breakdown cannot be reserved (409)", call("POST", f"/rentals/{R2}/confirm", ADMIN)[0] == 409)
call("POST", f"/gensets/{gid['DG-012']}/status", ADMIN, {"status": "AVAILABLE"})
s, r1 = call("POST", f"/rentals/{R1}/swap", ADMIN, {"gensetId": gid["DG-010"]})
check("swap moves the reservation", s == 200 and r1["genset"]["code"] == "DG-010" and gstat("DG-010") == "RESERVED" and gstat("DG-011") == "AVAILABLE", (s, r1))
check("swap to a genset that is not free refused (409)", call("POST", f"/rentals/{R1}/swap", ADMIN, {"gensetId": gid["DG-010"]})[0] == 409)
check("swap on a draft refused (409)", call("POST", f"/rentals/{R2}/swap", ADMIN, {"gensetId": gid["DG-011"]})[0] == 409)
s, _ = call("PUT", f"/rentals/{R1}", ADMIN, {**rbase, "gensetId": gid["DG-011"], "rentAmount": 90000})
s, r1 = call("GET", f"/rentals/{R1}", ADMIN)
check("editing a confirmed contract changes terms, not the genset", float(r1["contract"]["rentAmount"]) == 90000 and r1["genset"]["code"] == "DG-010")
# two people reserve the last free 125 kVA at the same moment
ra = rent(ADMIN, {**rbase, "gensetId": gid["DG-011"]})[1]["contract"]["id"]
rb = rent(ADMIN, {**rbase, "gensetId": gid["DG-011"]})[1]["contract"]["id"]
got = []
ts = [threading.Thread(target=lambda i=i: got.append(call("POST", f"/rentals/{i}/confirm", ADMIN)[0])) for i in (ra, rb)]
[t.start() for t in ts]; [t.join() for t in ts]
check("two confirms at once for one genset: one wins, one gets 409", sorted(got) == [200, 409] and gstat("DG-011") == "RESERVED", got)
loser = ra if call("GET", f"/rentals/{ra}", ADMIN)[1]["contract"]["status"] == "DRAFT" else rb
winner = rb if loser == ra else ra
s, c = call("POST", f"/rentals/{winner}/cancel", ADMIN)
check("cancel releases the genset", s == 200 and c["contract"]["status"] == "CANCELLED" and gstat("DG-011") == "AVAILABLE" and c["actions"] == [])
check("cancelled contract cannot be confirmed again (409)", call("POST", f"/rentals/{winner}/confirm", ADMIN)[0] == 409)
check("close before return refused (409)", call("POST", f"/rentals/{R1}/close", ADMIN)[0] == 409)
check("confirmed contract cannot be deleted (409)", call("DELETE", f"/rentals/{R1}", ADMIN)[0] == 409)
check("draft and cancelled contracts can be deleted", call("DELETE", f"/rentals/{loser}", ADMIN)[0] == 200 and call("DELETE", f"/rentals/{winner}", ADMIN)[0] == 200
      and call("DELETE", f"/rentals/{R2}", ADMIN)[0] == 200)
# from a rental quotation (2 gensets quoted)
okay(rq["id"])      # it was edited after its approval above
s, q1c = rent(ADMIN, {"quotationId": rq["id"], "startDate": iso(td)})
check("contract from a rental quotation copies its terms", s == 200 and float(q1c["contract"]["rentAmount"]) == 85000 and q1c["contract"]["rentBasis"] == "MONTH"
      and float(q1c["contract"]["depositRequired"]) == 170000 and float(q1c["contract"]["hoursIncluded"]) == 300 and q1c["contract"]["customerId"] == cmetro["id"]
      and q1c["quotationRef"]["refNo"] == rq["refNo"], (s, q1c))
s, q2c = rent(ADMIN, {"quotationId": rq["id"]})
s3, q3c = rent(ADMIN, {"quotationId": rq["id"]})
check("one contract per genset quoted: third refused (409)", s == 200 and s3 == 409, (s, s3, q3c))
call("POST", f"/rentals/{q2c['contract']['id']}/cancel", ADMIN)
s, q3c = rent(ADMIN, {"quotationId": rq["id"]})
check("a cancelled contract frees its place on the quotation", s == 200)
call("DELETE", f"/rentals/{q3c['contract']['id']}", ADMIN); call("DELETE", f"/rentals/{q2c['contract']['id']}", ADMIN)
check("contract from a sale quotation refused (400)", rent(ADMIN, {"quotationId": gq["id"]})[0] == 400)
# a rental quotation whose client was typed by hand (no saved customer picked)
s, qn = call("POST", "/quotations", ADMIN, {**rq_body, "customerId": None, "enquiryId": None, "clientName": "metro hospital"})
check("no rental contract from a quotation that is not approved (409)", rent(ADMIN, {"quotationId": qn["id"]})[0] == 409)
okay(qn["id"])
s2, cn = rent(ADMIN, {"quotationId": qn["id"]})
check("quotation without a picked customer: the saved customer of the same name is used", s == 200 and s2 == 200 and cn["contract"]["customerId"] == cmetro["id"], (s, s2, cn))
if s2 == 200: call("DELETE", f"/rentals/{cn['contract']['id']}", ADMIN)
s, qu = call("POST", "/quotations", ADMIN, {**rq_body, "customerId": None, "enquiryId": None, "clientName": "Nobody Saved Pvt Ltd"})
okay(qu["id"])
s2, cu = rent(ADMIN, {"quotationId": qu["id"]})
check("quotation for a client that is not a saved customer: refused with what to do", s == 200 and s2 == 400 and "saved customer" in cu.get("message", ""), (s, s2, cu))
s, ec = rent(ADMIN, {**rbase, "enquiryId": E1})
check("contract linked to an enquiry", s == 200 and ec["enquiryRef"]["id"] == E1)
s, ed = call("GET", f"/enquiries/{E1}", ADMIN)
check("enquiry lists its rental contracts", s == 200 and [x["refNo"] for x in ed["rentals"]] == [ec["contract"]["refNo"]], ed.get("rentals") if s == 200 else s)
check("enquiry of another customer refused (400)", rent(ADMIN, {**rbase, "enquiryId": E2})[0] == 400)
call("DELETE", f"/rentals/{ec['contract']['id']}", ADMIN)
check("someone without rental rights does not see contracts on the enquiry", call("GET", f"/enquiries/{E1}", AMIT)[1]["rentals"] == [])
# visibility and rights
grant("amit@accuratepowertech.local", ["RENTALS:VIEW"])
s, lst = call("GET", "/rentals", AMIT)
check("own-only role with RENTALS:VIEW sees every contract", s == 200 and {x["refNo"] for x in lst} >= {r1["contract"]["refNo"], q1c["contract"]["refNo"]} and call("GET", f"/rentals/{R1}", AMIT)[0] == 200, (s, lst))
check("RENTALS:VIEW alone cannot create, edit or confirm", rent(AMIT, rbase)[0] == 403 and call("PUT", f"/rentals/{R1}", AMIT, rbase)[0] == 403
      and call("POST", f"/rentals/{R1}/cancel", AMIT)[0] == 403)
s, lst = call("GET", "/rentals", ADMIN, params={"status": "CONFIRMED", "q": "dg-010"})
check("list filters by status and text; row carries customer and genset", s == 200 and [x["refNo"] for x in lst] == [r1["contract"]["refNo"]]
      and lst[0]["customerName"] == "Metro Hospital" and lst[0]["gensetCode"] == "DG-010" and float(lst[0]["kva"]) == 62.5 and lst[0]["statusLabel"] == "Confirmed", lst)
s, gd = call("GET", f"/gensets/{gid['DG-010']}", ADMIN)
check("genset detail shows the contract holding it", s == 200 and gd["currentContract"]["refNo"] == r1["contract"]["refNo"] and gd["currentContract"]["customerName"] == "Metro Hospital", gd)
conly = call("POST", "/customers", PRIYA, {"name": "Rental Only Constructions", "city": "Wakad"})[1]
s, oc = rent(ADMIN, {**rbase, "customerId": conly["id"]})
check("customer with rental contracts cannot be deleted (409)", s == 200 and call("DELETE", f"/customers/{conly['id']}", PRIYA)[0] == 409)
check("customer can be deleted once its contract is gone", call("DELETE", f"/rentals/{oc['contract']['id']}", ADMIN)[0] == 200 and call("DELETE", f"/customers/{conly['id']}", PRIYA)[0] == 200)
pic1 = lambda: {"file": ("signed.png", png((200, 200, 200)), "image/png")}
s, r1 = call("POST", f"/rentals/{R1}/photos", ADMIN, files=pic1())
check("signed-copy page uploaded", s == 200 and len(r1["photos"]) == 1 and call("GET", "/files", ADMIN, params={"key": r1["photos"][0]["imageKey"]}, raw=True)[0] == 200)
check("signed-copy page: not a picture refused", call("POST", f"/rentals/{R1}/photos", ADMIN, files={"file": ("a.txt", b"hello", "text/plain")})[0] == 400)
s, r1 = call("DELETE", f"/rentals/{R1}/photos/{r1['photos'][0]['id']}", ADMIN)
check("signed-copy page removed", s == 200 and r1["photos"] == [])
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"module": "RENTALS", "size": 200})
acts = {x["action"] for x in a["items"]} if s == 200 else set()
check("rental actions are in the activity log", {"CREATE", "CONFIRM", "SWAP", "CANCEL", "DELETE", "EDIT"} <= acts, acts)

print("\n== Rental deposit")
dep = lambda token, cid, body: call("POST", f"/rentals/{cid}/deposits", token, body)
held = lambda cid: float(call("GET", f"/rentals/{cid}", ADMIN)[1]["depositHeld"])
s, d = dep(ADMIN, R1, {"type": "RECEIVED", "amount": 50000, "date": iso(td), "mode": "Bank transfer", "reference": "UTR 4471", "note": "Advance deposit"})
check("deposit received is recorded", s == 200 and float(d["depositHeld"]) == 50000 and len(d["deposits"]) == 1 and d["deposits"][0]["type"] == "RECEIVED"
      and d["deposits"][0]["userName"] == "Rahul Admin" and d["deposits"][0]["reference"] == "UTR 4471", (s, d))
check("refund larger than the deposit held refused (409)", dep(ADMIN, R1, {"type": "REFUNDED", "amount": 60000})[0] == 409)
check("adjustment larger than the deposit held refused (409)", dep(ADMIN, R1, {"type": "ADJUSTED", "amount": 50000.01})[0] == 409)
check("zero amount refused", dep(ADMIN, R1, {"type": "RECEIVED", "amount": 0})[0] == 400)
check("negative amount refused", dep(ADMIN, R1, {"type": "RECEIVED", "amount": -100})[0] == 400)
check("missing amount refused", dep(ADMIN, R1, {"type": "RECEIVED"})[0] == 400)
check("unknown entry type refused", dep(ADMIN, R1, {"type": "LOAN", "amount": 10})[0] == 400)
check("date in the future refused", dep(ADMIN, R1, {"type": "RECEIVED", "amount": 10, "date": iso(td + _dt.timedelta(days=2))})[0] == 400)
s, d = dep(ADMIN, R1, {"type": "ADJUSTED", "amount": 10000, "note": "Cable damage"})
s2, d = dep(ADMIN, R1, {"type": "REFUNDED", "amount": 40000, "mode": "Bank transfer"})
check("adjust then refund brings the deposit held to zero", s == 200 and s2 == 200 and float(d["depositHeld"]) == 0 and len(d["deposits"]) == 3 and d["deposits"][1]["entryDate"] == iso(td), (s, s2, d))
check("VIEW right alone cannot add a deposit entry (403)", dep(AMIT, R1, {"type": "RECEIVED", "amount": 10})[0] == 403)
check("another company cannot add a deposit entry (404)", dep(OTHER_T, R1, {"type": "RECEIVED", "amount": 10})[0] == 404)
grant("priya@accuratepowertech.local", ["RENTALS:VIEW", "RENTALS:CREATE", "RENTALS:EDIT"])
ent = {x["type"]: x["id"] for x in d["deposits"]}
check("non-admin cannot delete a deposit entry (403)", call("DELETE", f"/rentals/{R1}/deposits/{ent['REFUNDED']}", PRIYA)[0] == 403)
check("deleting the receipt while money was refunded against it refused (409)", call("DELETE", f"/rentals/{R1}/deposits/{ent['RECEIVED']}", ADMIN)[0] == 409)
s, d = call("DELETE", f"/rentals/{R1}/deposits/{ent['REFUNDED']}", ADMIN)
check("admin deletes a wrong entry", s == 200 and float(d["depositHeld"]) == 40000 and len(d["deposits"]) == 2, (s, d))
check("entry of another contract not found (404)", call("DELETE", f"/rentals/{q1c['contract']['id']}/deposits/{ent['RECEIVED']}", ADMIN)[0] == 404)
s, d = dep(PRIYA, R1, {"type": "RECEIVED", "amount": 60000, "mode": "UPI"})
check("user with RENTALS:EDIT records a deposit; held is now the amount required", s == 200 and float(d["depositHeld"]) == 100000)
row = next(x for x in call("GET", "/rentals", ADMIN)[1] if x["id"] == R1)
check("list row shows deposit held and required", float(row["depositHeld"]) == 100000 and float(row["depositRequired"]) == 100000, row)
xc = rent(ADMIN, rbase)[1]["contract"]["id"]
dep(ADMIN, xc, {"type": "RECEIVED", "amount": 5000})
check("draft with deposit held cannot be deleted (409)", call("DELETE", f"/rentals/{xc}", ADMIN)[0] == 409)
call("POST", f"/rentals/{xc}/cancel", ADMIN)
check("cancelled contract takes no new deposit (409)", dep(ADMIN, xc, {"type": "RECEIVED", "amount": 10})[0] == 409)
check("cancelled contract cannot adjust the deposit (409)", dep(ADMIN, xc, {"type": "ADJUSTED", "amount": 10})[0] == 409)
check("cancelled contract can refund what it holds", dep(ADMIN, xc, {"type": "REFUNDED", "amount": 5000})[0] == 200 and held(xc) == 0)
check("cancelled contract with nothing held can be deleted", call("DELETE", f"/rentals/{xc}", ADMIN)[0] == 200)
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"module": "RENTALS", "action": "DEPOSIT", "size": 50})
check("deposit entries are in the activity log", s == 200 and a["total"] >= 6 and any("deleted" in (x["detail"] or "") for x in a["items"]), a.get("total") if s == 200 else s)

print("\n== Dispatch and return")
ho = lambda token, cid, kind, body: call("PUT", f"/rentals/{cid}/handovers/{kind}", token, body)
hphoto = lambda token, cid, kind, cap="": call("POST", f"/rentals/{cid}/handovers/{kind}/photos", token, params={"caption": cap}, files={"file": ("p.png", png((90, 120, 60)), "image/png")})
hdone = lambda token, cid, kind, body=None: call("POST", f"/rentals/{cid}/handovers/{kind}/complete", token, body or {})
rget = lambda cid: call("GET", f"/rentals/{cid}", ADMIN)[1]
gget = lambda code: call("GET", f"/gensets/{gid[code]}", ADMIN)[1]["genset"]
s, items = call("GET", "/rentals/checklist", ADMIN)
check("checklist has the 12 agreed items", s == 200 and len(items) == 12 and items[0] == "Canopy and body" and items[-1] == "Emergency stop", items)
now_s = _dt.datetime.now().replace(microsecond=0).isoformat()
hbody = {"at": now_s, "hourMeter": 1600, "fuelPercent": 80, "checklist": [{"item": i, "ok": True, "remark": ""} for i in items],
         "receivedBy": "Mr. Kale", "receivedPhone": "9822334455", "vehicleNo": "MH12 AB 1234", "challanNo": "DC-101", "notes": "Delivered with 20 m cable"}
check("dispatch on a draft contract refused (409)", ho(ADMIN, q1c["contract"]["id"], "dispatch", hbody)[0] == 409)
check("return before dispatch refused (409)", ho(ADMIN, R1, "return", hbody)[0] == 409)
check("unknown handover kind refused", ho(ADMIN, R1, "loan", hbody)[0] in (400, 404))
check("VIEW right alone cannot record a dispatch (403)", ho(AMIT, R1, "dispatch", hbody)[0] == 403)
check("another company cannot record our dispatch (404)", ho(OTHER_T, R1, "dispatch", hbody)[0] == 404)
check("negative hour meter refused naming the field", (lambda r: r[0] == 400 and "Hour meter" in r[1].get("message", ""))(ho(ADMIN, R1, "dispatch", {**hbody, "hourMeter": -1})))
check("hour meter with two decimals refused", (lambda r: r[0] == 400 and "Hour meter" in r[1].get("message", ""))(ho(ADMIN, R1, "dispatch", {**hbody, "hourMeter": 10.25})))
check("fuel above 100 refused naming the field", (lambda r: r[0] == 400 and "Fuel" in r[1].get("message", ""))(ho(ADMIN, R1, "dispatch", {**hbody, "fuelPercent": 101})))
check("fuel below 0 refused", ho(ADMIN, R1, "dispatch", {**hbody, "fuelPercent": -1})[0] == 400)
check("checklist item not on the list refused", ho(ADMIN, R1, "dispatch", {**hbody, "checklist": [{"item": "Paint colour", "ok": True}]})[0] == 400)
s, d = ho(ADMIN, R1, "dispatch", {**hbody, "checklist": [{"item": i, "ok": i != "Battery", "remark": "Terminal loose" if i == "Battery" else ""} for i in items]})
check("dispatch saved as a draft: nothing moves yet", s == 200 and d["dispatch"]["completed"] is False and d["contract"]["status"] == "CONFIRMED" and gstat("DG-010") == "RESERVED"
      and float(d["dispatch"]["hourMeter"]) == 1600 and d["dispatch"]["fuelPercent"] == 80 and len(d["dispatch"]["checklist"]) == 12
      and next(x for x in d["dispatch"]["checklist"] if x["item"] == "Battery") == {"item": "Battery", "ok": False, "remark": "Terminal loose"}, (s, d))
check("complete without a photo refused (409)", (lambda r: r[0] == 409 and "photo" in r[1].get("message", "").lower())(hdone(ADMIN, R1, "dispatch")))
s, d = hphoto(ADMIN, R1, "dispatch", "Hour meter at dispatch")
check("photo with caption added to the draft", s == 200 and len(d["dispatch"]["photos"]) == 1 and d["dispatch"]["photos"][0]["caption"] == "Hour meter at dispatch"
      and call("GET", "/files", ADMIN, params={"key": d["dispatch"]["photos"][0]["imageKey"]}, raw=True)[0] == 200, (s, d))
check("handover photo must be a picture", call("POST", f"/rentals/{R1}/handovers/dispatch/photos", ADMIN, files={"file": ("n.txt", b"not a picture", "text/plain")})[0] == 400)
check("complete without the signed date refused (409)", (lambda r: r[0] == 409 and "signed" in r[1].get("message", "").lower())(hdone(ADMIN, R1, "dispatch")))
call("PUT", f"/rentals/{R1}", ADMIN, {**rbase, "rentAmount": 90000, "signedOn": iso(td), "depositRequired": 200000})
check("complete with the deposit short refused (409)", (lambda r: r[0] == 409 and "deposit" in r[1].get("message", "").lower())(hdone(ADMIN, R1, "dispatch")))
check("non-admin cannot override (409)", hdone(PRIYA, R1, "dispatch", {"overrideReason": "Customer will pay tomorrow"})[0] == 409)
check("admin override needs a reason (409)", hdone(ADMIN, R1, "dispatch", {"overrideReason": "  "})[0] == 409)
check("refused attempts moved nothing", rget(R1)["contract"]["status"] == "CONFIRMED" and gstat("DG-010") == "RESERVED")
s, d = hdone(ADMIN, R1, "dispatch", {"overrideReason": "Old customer, balance deposit promised by Friday"})
g10 = gget("DG-010")
check("admin override completes the dispatch", s == 200 and d["contract"]["status"] == "ON_RENT" and d["dispatch"]["completed"] is True and d["actions"] == ["RETURN"]
      and d["contract"]["overrideReason"].startswith("Old customer") and d["contract"]["overrideBy"] == "Rahul Admin", (s, d))
check("genset is on rent at the site with the dispatch meter", g10["status"] == "ON_RENT" and g10["location"] == "Metro Hospital, Kothrud, Pune" and float(g10["hourMeter"]) == 1600, g10)
check("completing twice refused (409)", hdone(ADMIN, R1, "dispatch")[0] == 409)
check("completed dispatch cannot be discarded (409)", call("DELETE", f"/rentals/{R1}/handovers/dispatch", ADMIN)[0] == 409)
check("terms are locked after dispatch, end date and notes still editable", (lambda r: r[0] == 200 and float(r[1]["contract"]["rentAmount"]) == 90000 and r[1]["contract"]["notes"] == "Extended by a month")(
      call("PUT", f"/rentals/{R1}", ADMIN, {**rbase, "rentAmount": 1, "notes": "Extended by a month", "expectedEndDate": iso(td + _dt.timedelta(days=120))})))
check("contract on rent cannot be cancelled (409)", call("POST", f"/rentals/{R1}/cancel", ADMIN)[0] == 409)
yday = iso(td - _dt.timedelta(days=1))
check("the signed date can still be recorded after dispatch (signed copy arrives late)", (lambda r: r[0] == 200 and r[1]["contract"]["signedOn"] == yday)(
      call("PUT", f"/rentals/{R1}", ADMIN, {**rbase, "notes": "Extended by a month", "expectedEndDate": iso(td + _dt.timedelta(days=120)), "signedOn": yday})))
check("signed date in the future refused", call("PUT", f"/rentals/{R1}", ADMIN, {**rbase, "signedOn": iso(td + _dt.timedelta(days=2))})[0] == 400)
# the ordinary path, by a user with RENTALS:EDIT
Q1C = q1c["contract"]["id"]
call("PUT", f"/rentals/{Q1C}", PRIYA, {**rbase, "gensetId": gid["DG-011"], "signedOn": iso(td), "depositRequired": 170000})
call("POST", f"/rentals/{Q1C}/confirm", PRIYA)
dep(PRIYA, Q1C, {"type": "RECEIVED", "amount": 170000, "mode": "Cheque", "reference": "000123"})
ho(PRIYA, Q1C, "dispatch", {**hbody, "hourMeter": 3210.5})
hphoto(PRIYA, Q1C, "dispatch")
s, d = hdone(PRIYA, Q1C, "dispatch")
check("signed and deposit paid: dispatch completes without override", s == 200 and d["contract"]["status"] == "ON_RENT" and d["contract"]["overrideReason"] is None
      and d["dispatch"]["userName"] == "Priya Kulkarni" and gstat("DG-011") == "ON_RENT", (s, d.get("contract") if s == 200 else d))
check("another user cannot correct a completed dispatch (403)", ho(PRIYA, R1, "dispatch", {**hbody, "hourMeter": 1601})[0] == 403)
s, d = ho(PRIYA, Q1C, "dispatch", {**hbody, "hourMeter": 3215})
check("the author corrects a completed dispatch; the genset meter follows", s == 200 and float(d["dispatch"]["hourMeter"]) == 3215 and d["dispatch"]["completed"] is True
      and float(gget("DG-011")["hourMeter"]) == 3215, (s, d.get("dispatch") if s == 200 else d))
check("a correction cannot blank the meter", ho(PRIYA, Q1C, "dispatch", {**hbody, "hourMeter": None})[0] == 400)
# return
s, d = ho(ADMIN, R1, "return", {**hbody, "hourMeter": 1500, "fuelPercent": 40, "receivedBy": "Yard: Suresh", "notes": "Canopy dent on left door"})
check("return saved as a draft", s == 200 and d["returned"]["completed"] is False and d["contract"]["status"] == "ON_RENT")
hphoto(ADMIN, R1, "return", "Left door dent")
check("return with a meter below the dispatch meter refused naming the field", (lambda r: r[0] == 400 and "Hour meter" in r[1].get("message", ""))(hdone(ADMIN, R1, "return")))
check("return draft: fuel 101 refused", ho(ADMIN, R1, "return", {**hbody, "hourMeter": 1840.5, "fuelPercent": 101})[0] == 400)
ho(ADMIN, R1, "return", {**hbody, "hourMeter": 1840.5, "fuelPercent": 35, "receivedBy": "Yard: Suresh", "notes": "Canopy dent on left door"})
s, d = hdone(ADMIN, R1, "return")
g10 = gget("DG-010")
check("return completes: contract returned, genset to the yard for checking", s == 200 and d["contract"]["status"] == "RETURNED" and d["actions"] == ["CLOSE"]
      and g10["status"] == "IN_SERVICE" and g10["location"] is None and float(g10["hourMeter"]) == 1840.5, (s, g10))
check("a dispatch correction cannot go above the return meter", (lambda r: r[0] == 400 and "Hour meter" in r[1].get("message", ""))(ho(ADMIN, R1, "dispatch", {**hbody, "hourMeter": 2000})))
s, pdfb = call("GET", f"/rentals/{R1}/handovers/dispatch/sheet", AMIT, raw=True)
check("dispatch sheet prints for anyone who may view rentals", s == 200 and pdfb[:4] == b"%PDF")
check("return sheet prints", call("GET", f"/rentals/{R1}/handovers/return/sheet", ADMIN, raw=True)[1][:4] == b"%PDF")
check("sheet of a handover that does not exist (404)", call("GET", f"/rentals/{Q1C}/handovers/return/sheet", ADMIN, raw=True)[0] == 404)
for _ in range(29): hphoto(ADMIN, R1, "return")
check("a handover takes at most 30 photos", len(rget(R1)["returned"]["photos"]) == 30 and hphoto(ADMIN, R1, "return")[0] == 400)
ph = rget(R1)["returned"]["photos"]
check("photo removed from a handover", call("DELETE", f"/rentals/{R1}/handovers/return/photos/{ph[-1]['id']}", ADMIN)[0] == 200 and len(rget(R1)["returned"]["photos"]) == 29)
dph = rget(R1)["dispatch"]["photos"]
check("the last photo of a completed handover cannot be removed (409)", call("DELETE", f"/rentals/{R1}/handovers/dispatch/photos/{dph[0]['id']}", ADMIN)[0] == 409)
check("close while deposit is held refused (409)", (lambda r: r[0] == 409 and "deposit" in r[1].get("message", "").lower())(call("POST", f"/rentals/{R1}/close", ADMIN)))
dep(ADMIN, R1, {"type": "ADJUSTED", "amount": 20000, "note": "Left door dent"}); dep(ADMIN, R1, {"type": "REFUNDED", "amount": 80000})
check("close before the bills are final refused (409)", (lambda r: r[0] == 409 and "bill" in r[1].get("message", "").lower())(call("POST", f"/rentals/{R1}/close", ADMIN)))
check("bills of the returned contract finalised", finall(R1))
s, d = call("POST", f"/rentals/{R1}/close", ADMIN)
check("contract closes once the deposit is settled", s == 200 and d["contract"]["status"] == "CLOSED" and d["actions"] == [])
check("closed contract: no deposit entry, no edit, no correction (409)", dep(ADMIN, R1, {"type": "RECEIVED", "amount": 1})[0] == 409
      and call("PUT", f"/rentals/{R1}", ADMIN, rbase)[0] == 409 and ho(ADMIN, R1, "return", {**hbody, "hourMeter": 1900})[0] == 409)
check("returned genset goes back to available by hand", call("POST", f"/gensets/{gid['DG-010']}/status", ADMIN, {"status": "AVAILABLE"})[0] == 200)
s, gd = call("GET", f"/gensets/{gid['DG-010']}", ADMIN)
check("genset history lists the finished contract", gd["currentContract"] is None and [x["refNo"] for x in gd["pastContracts"]] == [f"RNT/{td.year}/1"], gd)
# a draft can be thrown away
dc = rent(ADMIN, {**rbase, "gensetId": gid["DG-010"], "depositRequired": 0})[1]["contract"]["id"]
call("POST", f"/rentals/{dc}/confirm", ADMIN)
ho(ADMIN, dc, "dispatch", hbody); hphoto(ADMIN, dc, "dispatch")
s, _ = call("DELETE", f"/rentals/{dc}/handovers/dispatch", ADMIN)
check("a draft dispatch is discarded and nothing moved", s == 200 and rget(dc)["dispatch"] is None and rget(dc)["contract"]["status"] == "CONFIRMED" and gstat("DG-010") == "RESERVED")
ho(ADMIN, dc, "dispatch", hbody)
check("cancelling a contract with a draft dispatch releases the genset", call("POST", f"/rentals/{dc}/cancel", ADMIN)[0] == 200 and gstat("DG-010") == "AVAILABLE"
      and call("DELETE", f"/rentals/{dc}", ADMIN)[0] == 200)
# rentals already running at go-live
obody = {**rbase, "gensetId": gid["DG-012"], "startDate": iso(td - _dt.timedelta(days=60)), "openingHourMeter": 5200, "billedUpToMeter": 5600, "depositRequired": 30000}
check("opening entry is for administrators (403)", call("POST", "/rentals/opening", PRIYA, obody)[0] == 403)
check("opening entry needs the opening meter", call("POST", "/rentals/opening", ADMIN, {**obody, "openingHourMeter": None})[0] == 400)
check("opening entry cannot start in the future", call("POST", "/rentals/opening", ADMIN, {**obody, "startDate": iso(td + _dt.timedelta(days=3))})[0] == 400)
check("opening entry needs a start date and a genset", call("POST", "/rentals/opening", ADMIN, {**obody, "startDate": None})[0] == 400
      and call("POST", "/rentals/opening", ADMIN, {**obody, "gensetId": None})[0] == 400)
check("opening entry on a genset already on rent refused (409)", call("POST", "/rentals/opening", ADMIN, {**obody, "gensetId": gid["DG-011"]})[0] == 409)
s, o = call("POST", "/rentals/opening", ADMIN, obody)
g12 = gget("DG-012")
check("opening entry: on rent from a past date, no photo, no deposit gate", s == 200 and o["contract"]["status"] == "ON_RENT" and o["contract"]["openingEntry"] is True
      and o["contract"]["startDate"] == iso(td - _dt.timedelta(days=60)) and o["dispatch"]["completed"] is True and o["dispatch"]["openingEntry"] is True
      and o["dispatch"]["photos"] == [] and float(o["dispatch"]["hourMeter"]) == 5200 and g12["status"] == "ON_RENT" and float(g12["hourMeter"]) == 5200
      and o["actions"] == ["RETURN"], (s, o))
s, d = dep(ADMIN, o["contract"]["id"], {"type": "RECEIVED", "amount": 30000, "date": iso(td - _dt.timedelta(days=60))})
check("deposit already held is entered with its real date", s == 200 and d["deposits"][0]["entryDate"] == iso(td - _dt.timedelta(days=60)))
s, cnt = call("GET", "/gensets/counts", ADMIN)
check("fleet counts follow the contracts", s == 200 and cnt["ON_RENT"] == 2 and cnt["RESERVED"] == 0, cnt)
s, free = call("GET", "/rentals/gensets", AMIT)
check("rental user without fleet rights still gets the free gensets to pick from", call("GET", "/gensets", AMIT)[0] == 403 and s == 200
      and {g["code"] for g in free} >= {"DG-010"} and all(g["status"] == "AVAILABLE" for g in free) and "DG-011" not in {g["code"] for g in free}, (s, free))
check("free gensets list needs a rental right", call("GET", "/rentals/gensets", SNEHA)[0] == 403)
s, a = call("GET", "/admin/activity/audit", ADMIN, params={"module": "RENTALS", "size": 300})
acts = {x["action"] for x in a["items"]} if s == 200 else set()
check("dispatch, return, correction, override, opening and close are in the activity log", {"DISPATCH", "RETURN", "CORRECT", "OVERRIDE", "OPENING", "CLOSE"} <= acts
      and any(x["action"] == "CORRECT" and "3210.5" in (x["detail"] or "") and "3215" in (x["detail"] or "") for x in a["items"]), acts)

# ---------------------------------------------------------------- 12. other company is isolated
print("\n== Tenant isolation")
s, r = call("POST", "/auth/register", body={"email": "owner@othersolar.local", "password": "Other@2026x", "companyName": "Other Solar"})
OTHER = r["token"]
check("second company registered", s == 200 and r["portal"] == "ADMIN")
check("other company sees no quotations", ids(OTHER) == [])
check("other company sees no customers", call("GET", "/customers", OTHER)[1] == [])
check("other company cannot open our customer (404)", call("GET", f"/customers/{c1['id']}", OTHER)[0] == 404)
check("other company sees no enquiries", call("GET", "/enquiries", OTHER)[1] == [])
check("other company cannot open our enquiry (404)", call("GET", f"/enquiries/{E1}", OTHER)[0] == 404)
check("other company sees no products or parts", call("GET", "/products", OTHER)[1] == [] and call("GET", "/parts", OTHER)[1] == [])
check("other company cannot use our part", call("POST", "/products", OTHER, {"businessLine": "GENSET", "name": "Steal", "parts": [{"partId": eng["id"], "qty": 1}]})[0] == 400)
check("other company cannot open our product (404)", call("GET", f"/products/{g1['id']}", OTHER)[0] == 404)
check("other company cannot edit our customer (404)", call("PUT", f"/customers/{c1['id']}", OTHER, {"name": "hack"})[0] == 404)
check("other company cannot open ours (404)", call("GET", f"/quotations/{q1['id']}", OTHER)[0] == 404)
check("other company cannot open our user (404)", call("GET", f"/admin/users/{aid}", OTHER)[0] == 404)
check("other company cannot read our photo", call("GET", "/files", OTHER, params={"key": panel}, raw=True)[0] == 403)
check("other company cannot read our photo via ../", call("GET", "/files", OTHER, params={"key": f"{r and call('GET','/me',OTHER)[1]['id']}/../{panel}"}, raw=True)[0] == 403)
s, oa = call("GET", "/admin/activity/audit", OTHER, params={"size": 200})
check("other company's audit trail is empty of our data", s == 200 and all("Shree Sai" not in (x["detail"] or "") for x in oa["items"]))

# ---------------------------------------------------------------- 13. findings of the whole-branch review
print("\n== Rental: review findings")
sid = people["sneha@accuratepowertech.local"]["id"]
call("PUT", f"/admin/users/{sid}/permissions", ADMIN, {"rights": ["RENTALS:VIEW", "RENTALS:CREATE", "RENTALS:EDIT", "FLEET:VIEW", "FLEET:CREATE"]})
s, cl = call("GET", "/customers", SNEHA)
check("a user with only rental rights can load the customer list for a new contract", s == 200 and any(c["id"] == cmetro["id"] for c in cl), s)
mkg = lambda code: call("POST", "/gensets", ADMIN, {"code": code, "kva": 62.5, "make": "Kirloskar", "model": "KG1", "serialNo": "SN-" + code,
                                                    "location": "Bhosari yard", "tankLitres": 120})[1]
x1 = mkg("DG-X1")
xget = lambda: call("GET", f"/gensets/{x1['id']}", ADMIN)[1]["genset"]
imp = lambda token, text: call("POST", "/gensets/import", token, params={"commit": "true"}, files={"file": ("f.csv", text.encode(), "text/csv")})
s, rp = imp(SNEHA, "Code,kVA\r\nDG-X1,125\r\n")
g = xget()
check("import without the right to edit gensets leaves an existing genset alone", s == 200 and rp["updated"] == 0 and rp["rows"][0]["status"] == "INVALID"
      and float(g["kva"]) == 62.5 and g["make"] == "Kirloskar", (s, rp))
s, rp = imp(ADMIN, "Code,kVA\r\nDG-X1,125\r\n")
g = xget()
check("import update keeps what the sheet leaves blank or has no column for", s == 200 and rp["updated"] == 1 and float(g["kva"]) == 125 and g["make"] == "Kirloskar"
      and g["serialNo"] == "SN-DG-X1" and g["location"] == "Bhosari yard" and float(g["tankLitres"]) == 120, (s, rp, g))
s, rp = imp(ADMIN, "Code,Serial number,Make,Model,kVA,Phase,Tank litres\r\nDG-X8,,,,62.5,,\r\nDG-X9,,,,770012345678,,\r\nDG-X7,,,,30,,990000000000\r\n")
check("oversized numbers in the sheet are bad rows, the good row still imports", s == 200 and rp.get("created") == 1
      and [r["status"] for r in rp.get("rows", [])] == ["NEW", "INVALID", "INVALID"], (s, rp))
check("tank size out of range refused on the genset form (400)", call("POST", "/gensets", ADMIN, {"code": "DG-X6", "kva": 30, "tankLitres": 990000000000})[0] == 400)
s, ex = enq(ADMIN, {"customerId": cmetro["id"], "businessLine": "GENSET", "title": "62.5 kVA on rent for site work", "capacity": 62.5})
xb = {**rbase, "gensetId": x1["id"], "depositRequired": 50000}
s, cx = rent(ADMIN, {**xb, "enquiryId": ex["enquiry"]["id"]})
CX = cx["contract"]["id"]
sd = call("DELETE", f"/enquiries/{ex['enquiry']['id']}", ADMIN)[0]
cur = rget(CX)["contract"]
s2 = call("PUT", f"/rentals/{CX}", ADMIN, {**xb, "enquiryId": cur["enquiryId"], "signedOn": iso(td)})[0]
check("deleting an enquiry unlinks its rental contracts, which can still be saved", sd == 200 and cur["enquiryId"] is None and s2 == 200, (sd, cur["enquiryId"], s2))
call("PUT", f"/rentals/{CX}", ADMIN, {**xb, "signedOn": iso(td)})
call("POST", f"/rentals/{CX}/confirm", ADMIN)
dep(ADMIN, CX, {"type": "RECEIVED", "amount": 50000}); dep(ADMIN, CX, {"type": "REFUNDED", "amount": 50000})
ho(SNEHA, CX, "dispatch", hbody); hphoto(SNEHA, CX, "dispatch"); hphoto(SNEHA, CX, "dispatch")
check("deposit received and then refunded does not open the dispatch gate (409)",
      (lambda r: r[0] == 409 and "eposit" in r[1].get("message", ""))(hdone(SNEHA, CX, "dispatch")))
dep(ADMIN, CX, {"type": "RECEIVED", "amount": 50000})
check("dispatch completes once the deposit is held", hdone(SNEHA, CX, "dispatch")[0] == 200 and rget(CX)["contract"]["status"] == "ON_RENT")
xph = rget(CX)["dispatch"]["photos"]
check("photo of a completed dispatch cannot be removed by someone who did not record it (403)",
      call("DELETE", f"/rentals/{CX}/handovers/dispatch/photos/{xph[0]['id']}", PRIYA)[0] == 403)
check("photo cannot be added to a completed dispatch by someone who did not record it (403)", hphoto(PRIYA, CX, "dispatch")[0] == 403)
sdel = call("DELETE", f"/rentals/{CX}/handovers/dispatch/photos/{xph[0]['id']}", ADMIN)[0]
s, au = call("GET", "/admin/activity/audit", ADMIN, params={"size": 40})
check("removing a photo from a completed dispatch is logged", sdel == 200 and any("photo" in (x["detail"] or "").lower() and cx["contract"]["refNo"] in (x["detail"] or "")
                                                                                 for x in au["items"]), sdel)
s, rp = imp(ADMIN, "Code,kVA,Location,Hour meter\r\nDG-X1,125,Yard B,5\r\n")
g = xget()
check("import does not move or re-meter a genset that is out on rent", s == 200 and g["location"] == rbase["siteAddress"] and float(g["hourMeter"]) == 1600, (s, g))
got = []
ts = [threading.Thread(target=lambda: got.append(dep(ADMIN, CX, {"type": "REFUNDED", "amount": 50000})[0])) for _ in range(2)]
[t.start() for t in ts]; [t.join() for t in ts]
check("two refunds of the whole deposit at the same moment: one goes through, one is refused", sorted(got) == [200, 409] and held(CX) == 0, (got, held(CX)))

# ================================================================ rental phase 2: meter to invoice
print("\n== Billing settings and rights")
check("Manager has no billing rights", not any(k.startswith("BILLING:") for k in set(call("GET", "/me", PRIYA)[1]["permissions"])))
s, comp2 = call("GET", "/company", ADMIN)
check("company billing settings have their defaults", s == 200 and float(comp2["rentGstPercent"]) == 18 and comp2["rentSacCode"] == "997319"
      and comp2["invoiceCreditDays"] == 7 and comp2["duesFromDate"] == iso(td), (s, {k: comp2.get(k) for k in ("rentGstPercent", "rentSacCode", "invoiceCreditDays", "duesFromDate")}))
cput = lambda **kw: call("PUT", "/company", ADMIN, {**comp2, **kw})
check("rent GST above 28 refused", cput(rentGstPercent=150)[0] == 400)
check("negative credit days refused", cput(invoiceCreditDays=-1)[0] == 400)
check("SAC code with letters refused", cput(rentSacCode="99AB")[0] == 400)
s, c3 = cput(rentGstPercent=12, rentSacCode="9973", invoiceCreditDays=15, duesFromDate=iso(td - _dt.timedelta(days=400)))
check("billing settings saved", s == 200 and float(c3["rentGstPercent"]) == 12 and c3["rentSacCode"] == "9973" and c3["invoiceCreditDays"] == 15
      and c3["duesFromDate"] == iso(td - _dt.timedelta(days=400)), (s, c3))
s, c4 = call("PUT", "/company", ADMIN, {"companyName": comp2["companyName"], "address": comp2["address"], "logoKey": comp2["logoKey"]})
check("a company save without billing fields keeps them", s == 200 and float(c4["rentGstPercent"]) == 12 and c4["invoiceCreditDays"] == 15, (s, c4))
cput(rentGstPercent=18, rentSacCode="997319", invoiceCreditDays=7, duesFromDate=iso(td - _dt.timedelta(days=400)))
gid.update({g["code"]: g["id"] for g in [mkg("DG-P1"), mkg("DG-P2"), mkg("DG-P3"), mkg("DG-P4"), mkg("DG-P5"), mkg("DG-P6")]})
ob2 = {**obody, "gensetId": gid["DG-P1"], "startDate": iso(td - _dt.timedelta(days=200)), "openingHourMeter": 900}
check("opening entry needs the meter on the billed-up-to date", (lambda r: r[0] == 400 and "meter" in r[1].get("message", "").lower())(
      call("POST", "/rentals/opening", ADMIN, {**ob2, "billedUpToMeter": None})))
check("billed-up-to meter below the opening meter refused", call("POST", "/rentals/opening", ADMIN, {**ob2, "billedUpToMeter": 800})[0] == 400)
check("billed-up-to date in the future refused", call("POST", "/rentals/opening", ADMIN, {**ob2, "billedUpToMeter": 1500, "billedUpTo": iso(td + _dt.timedelta(days=2))})[0] == 400)
bu = iso(td.replace(day=1) - _dt.timedelta(days=1))
s, op2 = call("POST", "/rentals/opening", ADMIN, {**ob2, "billedUpToMeter": 1500})
OP2 = op2["contract"]["id"] if s == 200 else None
check("opening entry stores billing start (default: end of last month)", s == 200 and op2["contract"]["billedUpTo"] == bu and float(op2["contract"]["billedUpToMeter"]) == 1500, (s, op2))
bs = lambda token, cid, body: call("PUT", f"/rentals/{cid}/billing-start", token, body)
check("billing start is for administrators (403)", bs(PRIYA, OP2, {"billedUpTo": bu, "billedUpToMeter": 1500})[0] == 403)
check("another company cannot set our billing start (404)", bs(OTHER_T, OP2, {"billedUpTo": bu, "billedUpToMeter": 1500})[0] == 404)
check("billing start needs both values", bs(ADMIN, OP2, {"billedUpTo": bu})[0] == 400)
s, d = bs(ADMIN, OP2, {"billedUpTo": bu, "billedUpToMeter": 1510.5})
check("administrator sets billing start", s == 200 and float(d["contract"]["billedUpToMeter"]) == 1510.5, (s, d))
opc = lambda token, cid, v: call("PUT", f"/rentals/{cid}/operator-charge", token, {"operatorCharge": v})
check("operator charge correction is for administrators (403)", opc(PRIYA, OP2, 9000)[0] == 403)
check("negative operator charge refused", opc(ADMIN, OP2, -1)[0] == 400)
s, d = opc(ADMIN, OP2, 9000)
check("administrator corrects the operator charge on a running contract", s == 200 and float(d["contract"]["operatorCharge"]) == 9000, (s, d))

print("\n== Meter readings")
ago = lambda days, h=0: (_dt.datetime.now().replace(microsecond=0) - _dt.timedelta(days=days, hours=h)).isoformat()
def onrent(code, days_ago, meter, **kw):
    """A contract whose genset went out days_ago days back: signed, no deposit, dispatch completed."""
    day = iso(td - _dt.timedelta(days=days_ago))
    s, r = rent(ADMIN, {**rbase, "gensetId": gid[code], "depositRequired": 0, "signedOn": day, "startDate": day, **kw})
    if s != 200: print("   onrent create failed", s, r); return None
    cid = r["contract"]["id"]
    call("POST", f"/rentals/{cid}/confirm", ADMIN)
    ho(ADMIN, cid, "dispatch", {**hbody, "at": ago(days_ago), "hourMeter": meter})
    hphoto(ADMIN, cid, "dispatch")
    s, d = hdone(ADMIN, cid, "dispatch")
    if s != 200: print("   onrent dispatch failed", s, d); return None
    return cid
rd = lambda token, cid, photo=True, **p: call("POST", f"/rentals/{cid}/readings", token, params=p,
                                               files={"file": ("m.png", png((40, 40, 40)), "image/png")} if photo else None)
rdel = lambda token, cid, rid: call("DELETE", f"/rentals/{cid}/readings/{rid}", token)
msg = lambda r, word: r[0] == 400 and word.lower() in (r[1] or {}).get("message", "").lower()
readings = lambda cid: rget(cid)["readings"]
s, cf = rent(ADMIN, {**rbase, "gensetId": gid["DG-P3"], "depositRequired": 0, "signedOn": iso(td)})
CF = cf["contract"]["id"]
call("POST", f"/rentals/{CF}/confirm", ADMIN)
check("reading before dispatch refused (409)", rd(ADMIN, CF, takenAt=ago(0), hourMeter=10)[0] == 409)
check("dispatch dated in the future refused", msg(ho(ADMIN, CF, "dispatch", {**hbody, "at": ago(-3)}), "future"))
call("POST", f"/rentals/{CF}/cancel", ADMIN)
RD = onrent("DG-P2", 45, 1600)
check("reading without a photo refused naming the photo", msg(rd(ADMIN, RD, photo=False, takenAt=ago(30), hourMeter=1700), "photo"))
check("reading photo must be a picture", call("POST", f"/rentals/{RD}/readings", ADMIN, params={"takenAt": ago(30), "hourMeter": 1700},
      files={"file": ("n.txt", b"not a picture", "text/plain")})[0] == 400)
check("reading below the dispatch meter refused naming the field", msg(rd(ADMIN, RD, takenAt=ago(30), hourMeter=1500), "Hour meter"))
check("reading with two decimals refused", msg(rd(ADMIN, RD, takenAt=ago(30), hourMeter=1700.25), "Hour meter"))
check("reading without a meter value refused", msg(rd(ADMIN, RD, takenAt=ago(30)), "Hour meter"))
check("reading dated in the future refused", msg(rd(ADMIN, RD, takenAt=ago(-2), hourMeter=1700), "future"))
check("reading dated before dispatch refused", msg(rd(ADMIN, RD, takenAt=ago(50), hourMeter=1700), "dispatch"))
check("fuel level above 100 refused", msg(rd(ADMIN, RD, takenAt=ago(30), hourMeter=1700, fuelPercent=120), "Fuel"))
check("RENTALS:VIEW alone cannot add a reading (403)", rd(AMIT, RD, takenAt=ago(30), hourMeter=1700)[0] == 403)
check("another company cannot add a reading to our contract (404)", rd(OTHER_T, RD, takenAt=ago(30), hourMeter=1700)[0] == 404)
s, rs = rd(PRIYA, RD, takenAt=ago(30), hourMeter=1700.5, fuelPercent=60, note="Monthly visit")
check("reading saved with hours since dispatch; genset meter follows", s == 200 and len(readings(RD)) == 1 and float(readings(RD)[0]["hoursSincePrevious"]) == 100.5
      and readings(RD)[0]["userName"] == "Priya Kulkarni" and readings(RD)[0]["fuelPercent"] == 60 and float(gget("DG-P2")["hourMeter"]) == 1700.5
      and call("GET", "/files", ADMIN, params={"key": readings(RD)[0]["imageKey"]}, raw=True)[0] == 200, (s, rs))
check("reading dated before the previous reading refused", msg(rd(ADMIN, RD, takenAt=ago(35), hourMeter=1800), "previous"))
check("reading below the previous reading refused", msg(rd(ADMIN, RD, takenAt=ago(20), hourMeter=1650), "Hour meter"))
s, _ = rd(SNEHA, RD, takenAt=ago(20), hourMeter=1790)
R2ID = readings(RD)[-1]["id"]
check("second reading counts hours from the first", s == 200 and float(readings(RD)[-1]["hoursSincePrevious"]) == 89.5)
chg = {"takenAt": ago(10), "hourMeter": 5, "meterChange": "true", "oldMeterFinal": 1800, "meterChangeReason": "Old meter failed, replaced by service"}
check("meter replacement is for administrators (403)", rd(PRIYA, RD, **chg)[0] == 403)
check("meter replacement needs a reason", msg(rd(ADMIN, RD, **{**chg, "meterChangeReason": " "}), "reason"))
check("meter replacement needs the old meter's last reading", msg(rd(ADMIN, RD, **{k: v for k, v in chg.items() if k != "oldMeterFinal"}), "old meter"))
check("old meter's last reading cannot be below the previous reading", msg(rd(ADMIN, RD, **{**chg, "oldMeterFinal": 1700}), "old meter"))
s, _ = rd(ADMIN, RD, **chg)
CHID = readings(RD)[-1]["id"]
check("meter replacement saved: hours up to the old meter's last reading, genset shows the new meter", s == 200
      and float(readings(RD)[-1]["hoursSincePrevious"]) == 10 and readings(RD)[-1]["meterChange"] is True and float(gget("DG-P2")["hourMeter"]) == 5, (s, readings(RD)[-1]))
s, _ = rd(PRIYA, RD, takenAt=ago(5), hourMeter=45)
check("next reading is counted from the new meter's start", s == 200 and float(readings(RD)[-1]["hoursSincePrevious"]) == 40)
check("reading below the new meter's last reading refused", msg(rd(ADMIN, RD, takenAt=ago(4), hourMeter=3), "Hour meter"))
s, _ = rd(PRIYA, RD, takenAt=ago(2), hourMeter=15400)
SLIP = readings(RD)[-1]["id"]
check("a slipped digit is accepted (it is not lower) and blocks the right value", s == 200 and msg(rd(PRIYA, RD, takenAt=ago(1), hourMeter=54), "Hour meter"))
check("another person cannot delete the reading (403)", rdel(SNEHA, RD, SLIP)[0] == 403)
check("another company cannot delete the reading (404)", rdel(OTHER_T, RD, SLIP)[0] == 404)
check("a meter replacement that is not the last reading cannot be deleted (409)", rdel(ADMIN, RD, CHID)[0] == 409)
check("author deletes the wrong reading; genset meter falls back", rdel(PRIYA, RD, SLIP)[0] in (200, 204) and float(gget("DG-P2")["hourMeter"]) == 45
      and len(readings(RD)) == 4 and call("GET", f"/rentals/{RD}/readings/{SLIP}", ADMIN)[0] in (404, 405))
check("the right value is then accepted", rd(PRIYA, RD, takenAt=ago(1), hourMeter=54)[0] == 200)
check("administrator can delete another person's reading", rdel(ADMIN, RD, R2ID)[0] in (200, 204) and len(readings(RD)) == 4
      and float(readings(RD)[1]["hoursSincePrevious"]) == 99.5)
rb = {**hbody, "at": ago(0), "hourMeter": 50, "fuelPercent": 40}
check("return dated before dispatch refused", msg(ho(ADMIN, RD, "return", {**rb, "at": ago(60)}), "dispatch"))
check("return dated before the last reading refused", msg(ho(ADMIN, RD, "return", {**rb, "at": ago(3)}), "reading"))
ho(ADMIN, RD, "return", rb); hphoto(ADMIN, RD, "return")
check("return below the last reading of the new meter refused", msg(hdone(ADMIN, RD, "return"), "Hour meter"))
ho(ADMIN, RD, "return", {**rb, "hourMeter": 60})
check("return above it accepted although below the dispatch meter", hdone(ADMIN, RD, "return")[0] == 200 and rget(RD)["contract"]["status"] == "RETURNED")
check("no reading after the genset is back (409)", rd(ADMIN, RD, takenAt=ago(0), hourMeter=70)[0] == 409)
check("after the genset is back an administrator can still delete a wrong site reading", rdel(ADMIN, RD, readings(RD)[-1]["id"])[0] in (200, 204))
while readings(RD)[-1]["id"] != CHID and rdel(ADMIN, RD, readings(RD)[-1]["id"])[0] in (200, 204): pass
check("after the genset is back the meter replacement the return was read on cannot be deleted (409)", readings(RD)[-1]["id"] == CHID
      and (lambda r: r[0] == 409 and "replace" in r[1].get("message", "").lower())(rdel(ADMIN, RD, CHID)), readings(RD)[-1])

print("\n== Diesel fills")
fuel = lambda token, cid, photo=False, **p: call("POST", f"/rentals/{cid}/fuel", token, params=p,
                                                  files={"file": ("bill.png", png((200, 180, 40)), "image/png")} if photo else None)
fdel = lambda token, cid, fid: call("DELETE", f"/rentals/{cid}/fuel/{fid}", token)
fills = lambda cid: rget(cid)["fuelEntries"]
day = lambda n: iso(td - _dt.timedelta(days=n))
FU = onrent("DG-P3", 40, 500, fuelBy="OWNER")
check("diesel fill on a contract where the customer buys diesel refused (409)", fuel(ADMIN, OP2, entryDate=day(5), litres=40, rate=90)[0] == 409)
check("diesel fill after the genset is back refused (409)", fuel(ADMIN, RD, entryDate=day(5), litres=40, rate=90)[0] == 409)
check("zero litres refused naming the field", msg(fuel(ADMIN, FU, entryDate=day(5), litres=0, rate=90), "Litres"))
check("litres with three decimals refused", msg(fuel(ADMIN, FU, entryDate=day(5), litres=40.125, rate=90), "Litres"))
check("zero rate refused naming the field", msg(fuel(ADMIN, FU, entryDate=day(5), litres=40, rate=0), "Rate"))
check("missing rate refused", msg(fuel(ADMIN, FU, entryDate=day(5), litres=40), "Rate"))
check("fill dated in the future refused", msg(fuel(ADMIN, FU, entryDate=day(-3), litres=40, rate=90), "future"))
check("fill dated before dispatch refused", msg(fuel(ADMIN, FU, entryDate=day(60), litres=40, rate=90), "dispatch"))
check("RENTALS:VIEW alone cannot add a fill (403)", fuel(AMIT, FU, entryDate=day(5), litres=40, rate=90)[0] == 403)
check("another company cannot add a fill (404)", fuel(OTHER_T, FU, entryDate=day(5), litres=40, rate=90)[0] == 404)
s, _ = fuel(PRIYA, FU, photo=True, entryDate=day(20), litres=45.25, rate=92.37, note="Pump bill 118")
f0 = fills(FU)[0] if s == 200 else {}
check("fill saved with amount rounded to paise and its photo", s == 200 and float(f0["amount"]) == 4179.74 and float(f0["litres"]) == 45.25
      and f0["userName"] == "Priya Kulkarni" and call("GET", "/files", ADMIN, params={"key": f0["imageKey"]}, raw=True)[0] == 200, (s, f0))
s, _ = fuel(SNEHA, FU, entryDate=day(25), litres=40, rate=90)
check("fill without a photo saved; list is in date order", s == 200 and [float(x["litres"]) for x in fills(FU)] == [40, 45.25] and fills(FU)[0]["imageKey"] is None)
check("another person cannot delete the fill (403)", fdel(SNEHA, FU, f0["id"])[0] == 403)
check("another company cannot delete the fill (404)", fdel(OTHER_T, FU, f0["id"])[0] == 404)
s, _ = fuel(PRIYA, FU, entryDate=day(3), litres=10, rate=91)
check("author deletes own fill", s == 200 and fdel(PRIYA, FU, fills(FU)[-1]["id"])[0] in (200, 204) and len(fills(FU)) == 2)

print("\n== Rent bills (drafts)")
import calendar
from decimal import Decimal as Dc, ROUND_HALF_UP
mend = lambda d: d.replace(day=calendar.monthrange(d.year, d.month)[1])
def pers(start, through):
    """Billing periods: from start to its month end, then calendar months, the last one cut at through."""
    out, f = [], start
    while f <= through:
        e = mend(f); out.append((f, min(e, through))); f = e + _dt.timedelta(days=1)
    return out
pdays = lambda p: (p[1] - p[0]).days + 1
pfull = lambda p: p[0].day == 1 and p[1] == mend(p[0])
shr = lambda monthly, p: float(Dc(monthly) if pfull(p) else (Dc(monthly) * pdays(p) / mend(p[0]).day).quantize(Dc("0.01"), ROUND_HALF_UP))
inc_h = lambda hours, p: Dc(hours) if pfull(p) else (Dc(hours) * pdays(p) / mend(p[0]).day).quantize(Dc("0.1"), ROUND_HALF_UP)
at10 = lambda d: _dt.datetime.combine(d, _dt.time(10, 0)).isoformat()
bills = lambda cid, t=None: call("GET", "/billing/bills", t or ADMIN, params={"contractId": cid})[1]
bill = lambda bid, t=None: call("GET", f"/billing/bills/{bid}", t or ADMIN)
kinds = lambda v: [l["kind"] for l in v["lines"]]
ln = lambda v, kind: [l for l in v["lines"] if l["kind"] == kind]
prep = lambda t: call("POST", "/billing/prepare", t)
grant("vikram@accuratepowertech.local", ["BILLING:VIEW"])
grant("sneha@accuratepowertech.local", ["BILLING:VIEW", "BILLING:CREATE"])
BILLER = SNEHA
gid.update({g["code"]: g["id"] for g in [mkg("DG-P7"), mkg("DG-P8"), mkg("DG-P9"), mkg("DG-P10"), mkg("DG-P11"), mkg("DG-P12")]})
D45 = td - _dt.timedelta(days=45)
PS = pers(D45, mend(td)); E0 = PS[0][1]
BL = onrent("DG-P4", 45, 1000, fuelBy="OWNER")
blref = rget(BL)["contract"]["refNo"]
bl = bills(BL)
check("dispatch makes a draft bill for every period so far", [(b["periodFrom"], b["periodTo"], b["status"], b["finalBill"]) for b in bl]
      == [(iso(x), iso(y), "DRAFT", False) for x, y in PS], bl)
s, v0 = bill(bl[0]["id"])
check("first bill: rent for the first period and the transport charge", s == 200 and kinds(v0) == ["RENT", "TRANSPORT"]
      and float(v0["lines"][0]["amount"]) == shr(85000, PS[0]) and float(v0["lines"][1]["amount"]) == 12000 and v0["missingReading"] is None, v0)
check("first line names the period, the genset and the contract", s == 200 and "DG-P4" in v0["lines"][0]["description"] and blref in v0["lines"][0]["description"]
      and str(PS[0][1].year) in v0["lines"][0]["description"], v0["lines"][0] if s == 200 else v0)
sub0 = Dc(str(v0["bill"]["subtotal"]))
check("bill shows GST at the company's rate and the total", float(v0["gst"]) == float((sub0 * Dc("0.18")).quantize(Dc("0.01"), ROUND_HALF_UP))
      and float(v0["total"]) == float(sub0 + (sub0 * Dc("0.18")).quantize(Dc("0.01"), ROUND_HALF_UP)) and v0["contractRef"] == blref and v0["customerName"] == cmetro["name"], v0)
s, v1 = bill(bl[1]["id"])
check("second bill waits for the month-end reading and names the genset", s == 200 and "DG-P4" in (v1["missingReading"] or "") and not ln(v1, "EXTRA_HOURS")
      and float(ln(v1, "RENT")[0]["amount"]) == shr(85000, PS[1]) and not ln(v1, "TRANSPORT") and bills(BL)[1]["missingReading"] is True, v1)
rd(PRIYA, BL, takenAt=at10(E0 + _dt.timedelta(days=1)), hourMeter=1400)
v1 = bill(bl[1]["id"])[1]
inc0 = inc_h(300, PS[0]); ext0 = max(Dc(0), Dc(400) - inc0)
check("a reading near the month end closes the period: hours run, included and extra", v1["missingReading"] is None and float(v1["bill"]["hoursRun"]) == 400
      and float(v1["bill"]["hoursIncluded"]) == float(inc0) and float(v1["bill"]["extraHours"]) == float(ext0) and float(v1["bill"]["openingMeter"]) == 1000
      and float(v1["bill"]["closingMeter"]) == 1400 and float(ln(v1, "EXTRA_HOURS")[0]["amount"]) == float(ext0 * 250), (v1, inc0, ext0))
fuel(PRIYA, BL, entryDate=iso(D45), litres=45.25, rate=92.37)
v1 = bill(bl[1]["id"])[1]
check("diesel of the period before is charged, rounded to paise; not on the first bill", float(ln(v1, "DIESEL")[0]["amount"]) == 4179.74 and not ln(bill(bl[0]["id"])[1], "DIESEL"), v1)
check("deleting the reading takes the running hours off the draft again (diesel stays)", rdel(PRIYA, BL, readings(BL)[0]["id"])[0] in (200, 204)
      and (lambda v: "DG-P4" in (v["missingReading"] or "") and not ln(v, "EXTRA_HOURS") and len(ln(v, "DIESEL")) == 1)(bill(bl[1]["id"])[1]))
rd(PRIYA, BL, takenAt=at10(E0 + _dt.timedelta(days=1)), hourMeter=1400)
B1 = bl[1]["id"]
ol = lambda t, bid, body: call("POST", f"/billing/bills/{bid}/lines", t, body)
other = {"description": "Cable hire, 20 m", "qty": 2, "uom": "nos", "rate": 750}
check("BILLING:VIEW alone cannot add a line (403)", ol(VIKRAM, B1, other)[0] == 403)
check("a line needs a description", msg(ol(BILLER, B1, {**other, "description": " "}), "Description"))
check("a line needs a quantity above zero", msg(ol(BILLER, B1, {**other, "qty": 0}), "Quantity"))
check("a line needs a rate", msg(ol(BILLER, B1, {**other, "rate": 0}), "Rate"))
subb = float(bill(B1)[1]["bill"]["subtotal"])
s, v = ol(BILLER, B1, other)
OL = ln(v, "OTHER")[0]["id"] if s == 200 else None
check("other line added after the calculated lines; subtotal follows", s == 200 and v["lines"][-1]["kind"] == "OTHER" and float(v["lines"][-1]["amount"]) == 1500
      and round(float(v["bill"]["subtotal"]) - subb, 2) == 1500, (s, v))
s, v = call("PUT", f"/billing/bills/{B1}/lines/{OL}", BILLER, {"description": "Goodwill discount", "qty": 1, "uom": "lot", "rate": -500})
check("other line edited; a negative rate is a discount", s == 200 and float(ln(v, "OTHER")[0]["amount"]) == -500 and round(float(v["bill"]["subtotal"]) - subb, 2) == -500, (s, v))
check("other line survives recalculation", (lambda v: len(ln(v, "OTHER")) == 1 and ln(v, "OTHER")[0]["id"] == OL and v["lines"][-1]["kind"] == "OTHER")(bill(B1)[1]))
check("a calculated line cannot be edited or deleted", call("DELETE", f"/billing/bills/{B1}/lines/{ln(bill(B1)[1], 'RENT')[0]['id']}", BILLER)[0] in (400, 409))
check("other line deleted", call("DELETE", f"/billing/bills/{B1}/lines/{OL}", BILLER)[0] == 200 and not ln(bill(B1)[1], "OTHER"))
check("no BILLING right: bills refused (403)", call("GET", "/billing/bills", PRIYA)[0] == 403 and bill(B1, PRIYA)[0] == 403)
check("another company cannot open our bill (404) and sees none of ours", bill(B1, OTHER_T)[0] == 404 and bills(BL, OTHER_T) == [])
check("BILLING:VIEW opens the bill and sees every draft", bill(B1, VIKRAM)[0] == 200 and {b["id"] for b in bl} <= {b["id"] for b in call("GET", "/billing/bills", VIKRAM, params={"status": "DRAFT"})[1]})
check("contract page lists its bills for a billing user only", len(rget(BL)["bills"]) == len(PS) and call("GET", f"/rentals/{BL}", PRIYA)[1]["bills"] == [])
# day basis: nothing ahead, a bill once the period has ended
DY = onrent("DG-P6", 45, 200, rentBasis="DAY", rentAmount=3000, hoursIncluded=8, extraHourRate=250, operatorCharge=500)
ended = [x for x in pers(D45, td) if x[1] < td]
check("day basis: no bill at dispatch", bills(DY) == [])
check("prepare bills needs BILLING:CREATE (403)", prep(VIKRAM)[0] == 403)
s, pr = prep(BILLER)
dyb = bills(DY)
check("prepare makes the day-basis bills of the periods that have ended", s == 200 and pr["created"] >= len(ended) and [(b["periodFrom"], b["periodTo"]) for b in dyb]
      == [(iso(x), iso(y)) for x, y in ended], (s, pr, dyb))
check("prepare twice makes nothing new", prep(BILLER)[1]["created"] == 0 and len(bills(DY)) == len(ended) and len(bills(BL)) == len(PS))
vd = bill(dyb[0]["id"])[1]
check("day-basis bill: rate per day, operator per day, transport once, usage of its own period awaited", kinds(vd) == ["RENT", "OPERATOR", "TRANSPORT"]
      and float(vd["lines"][0]["qty"]) == pdays(ended[0]) and float(vd["lines"][0]["amount"]) == 3000 * pdays(ended[0])
      and float(vd["lines"][1]["amount"]) == 500 * pdays(ended[0]) and "DG-P6" in (vd["missingReading"] or ""), vd)
# rent already billed by hand up to a day: billing starts the day after, from that meter, without transport
ob = bills(OP2)
check("opening entry bills from the day after its billed-up-to date, no transport", len(ob) == 1 and ob[0]["periodFrom"] == iso(td.replace(day=1))
      and kinds(bill(ob[0]["id"])[1]) == ["RENT", "OPERATOR"] and float(bill(ob[0]["id"])[1]["bill"]["subtotal"]) == 94000, ob)
BS = onrent("DG-P7", 45, 700)
check("billing start moved to the end of the dispatch month drops the first draft and the transport line", bs(ADMIN, BS, {"billedUpTo": iso(E0), "billedUpToMeter": 950})[0] == 200
      and [b["periodFrom"] for b in bills(BS)] == [iso(x) for x, _ in PS[1:]] and kinds(bill(bills(BS)[0]["id"])[1]) == ["RENT"], bills(BS))
# return: the open month is cut to the return day and the final bill appears
RB = onrent("DG-P5", 45, 3000)
rd(PRIYA, RB, takenAt=at10(E0 + _dt.timedelta(days=1)), hourMeter=3100)
ho(ADMIN, RB, "return", {**hbody, "at": ago(0), "hourMeter": 3200, "fuelPercent": 40}); hphoto(ADMIN, RB, "return")
check("return completed on a billed contract", hdone(ADMIN, RB, "return")[0] == 200)
rb = bills(RB)
PR = pers(D45, td)
check("return cuts the open month to the return day and adds the final bill", [(b["periodFrom"], b["periodTo"], b["finalBill"]) for b in rb]
      == [(iso(x), iso(y), False) for x, y in PR] + [(iso(PR[-1][0]), iso(td), True)], rb)
vl = bill(rb[-2]["id"])[1]; vf = bill(rb[-1]["id"])[1]
check("rent of the last month is for the days up to the return", float(ln(vl, "RENT")[0]["amount"]) == shr(85000, PR[-1]), vl)
short = [l for l in ln(vf, "OTHER") if "Diesel short" in l["description"]]
check("final bill: no rent ahead; diesel shortfall suggested without a rate", not ln(vf, "RENT") and not ln(vf, "TRANSPORT") and len(short) == 1
      and float(short[0]["qty"]) == 48 and float(short[0]["amount"]) == 0, vf)
if len(PR) == 2:
    check("final bill charges the running hours of the last days, from the last month-end reading to the return", float(vf["bill"]["hoursRun"]) == 100
          and float(vf["bill"]["openingMeter"]) == 3100 and float(vf["bill"]["closingMeter"]) == 3200 and vf["missingReading"] is None, vf)
ho(ADMIN, BS, "return", {**hbody, "at": ago(0), "hourMeter": 1000, "fuelPercent": 80}); hphoto(ADMIN, BS, "return"); hdone(ADMIN, BS, "return")
vfs = bill(bills(BS)[-1]["id"])[1]
if len(PR) == 2:
    check("usage after a billing start counts from the billed-up-to meter", vfs["bill"]["finalBill"] is True and float(vfs["bill"]["openingMeter"]) == 950
          and float(vfs["bill"]["hoursRun"]) == 50, vfs)
check("no shortfall line when the tank came back as full as it left", not ln(vfs, "OTHER"), vfs)

print("\n== Rent bill to invoice")
reopen = lambda t, bid, reason="Wrong rate on the contract": call("POST", f"/billing/bills/{bid}/reopen", t, {"reason": reason})
qlist = lambda: call("GET", "/quotations", ADMIN)[1]
invno = lambda ref: int(ref.rsplit("/", 1)[1])
maxinv = lambda: max([invno(q["refNo"]) for q in qlist() if q["docType"] == "INVOICE" and q["refNo"].startswith(f"INV/{td.year}/")] or [0])
bl = bills(BL)
check("BILLING:CREATE alone cannot finalise (403)", fin(BILLER, bl[0]["id"])[0] == 403)
check("another company cannot finalise our bill (404)", fin(OTHER_T, bl[0]["id"])[0] == 404)
check("bills are finalised in order (409)", (lambda r: r[0] == 409 and "first" in r[1].get("message", ""))(fin(ADMIN, bl[1]["id"])))
grant("sneha@accuratepowertech.local", ["BILLING:EDIT"])
n0 = maxinv()
s, f0 = fin(BILLER, bl[0]["id"])
check("first bill finalised into the next tax invoice number", s == 200 and f0["bill"]["status"] == "FINAL" and f0["invoice"]["refNo"] == f"INV/{td.year}/{n0 + 1}"
      and f0["bill"]["finalisedBy"] == "Sneha Joshi", (s, f0, n0))
IV0 = f0["invoice"]["id"]
inv = call("GET", f"/quotations/{IV0}", ADMIN)[1]
check("invoice: tax invoice for the contract's customer, GST 18, due in 7 days, site as place", inv["docType"] == "INVOICE" and inv["businessLine"] == "GENSET"
      and inv["customerId"] == cmetro["id"] and inv["clientName"] == cmetro["name"] and float(inv["gstPercent"]) == 18 and inv["quoteDate"] == iso(td)
      and inv["dueDate"] == iso(td + _dt.timedelta(days=7)) and inv["projectLocation"] == rbase["siteAddress"] and inv["rentalBillId"] == bl[0]["id"], inv)
check("invoice items are the bill lines, each with the SAC code; totals agree", [(i["equipment"], float(i["qty"]), float(i["unitPrice"]), i["hsn"]) for i in inv["items"]]
      == [(l["description"], float(l["qty"]), float(l["rate"]), "997319") for l in f0["lines"]] and float(inv["total"]) == float(f0["total"]), (inv["items"], f0["lines"]))
check("first invoice line names the period, the genset and the contract", "DG-P4" in inv["items"][0]["equipment"] and blref in inv["items"][0]["equipment"]
      and "Rent for" in inv["items"][0]["equipment"])
txt = " ".join(x["content"] or "" for x in inv["sections"])
check("invoice text says when it is payable and has no sale-of-goods wording", "Payable by" in txt and "goods" not in txt and "18% per annum" not in txt
      and any(x["title"] == "Bank details" for x in inv["sections"]), txt)
check("rent invoice is in the statements list and prints", any(q["id"] == IV0 and q["rentalBillId"] == bl[0]["id"] for q in qlist())
      and call("GET", f"/quotations/{IV0}/pdf", ADMIN, raw=True)[1][:4] == b"%PDF")
check("rent invoice cannot be edited, duplicated, converted or deleted from statements (409)", call("PUT", f"/quotations/{IV0}", ADMIN, inv)[0] == 409
      and call("POST", f"/quotations/{IV0}/clone", ADMIN)[0] == 409 and call("POST", f"/quotations/{IV0}/convert", ADMIN, params={"type": "PROFORMA"})[0] == 409
      and call("DELETE", f"/quotations/{IV0}", ADMIN)[0] == 409 and call("GET", f"/quotations/{IV0}", ADMIN)[0] == 200)
s, bi = call("GET", f"/billing/invoices/{IV0}", VIKRAM)
check("billing user opens the rent invoice through billing", s == 200 and bi["refNo"] == f0["invoice"]["refNo"] and float(bi["total"]) == float(f0["total"])
      and len(bi["items"]) == len(f0["lines"]) and bi["billId"] == bl[0]["id"] and bi["contractRef"] == blref, (s, bi))
sale = next(q for q in qlist() if q["docType"] == "INVOICE" and not q["rentalBillId"])
check("billing endpoints do not open a sale invoice (404), another company's (404) or without the right (403)", call("GET", f"/billing/invoices/{sale['id']}", VIKRAM)[0] == 404
      and call("GET", f"/billing/invoices/{IV0}", OTHER_T)[0] == 404 and call("GET", f"/billing/invoices/{IV0}", PRIYA)[0] == 403)
check("rent invoice PDF through billing", call("GET", f"/billing/invoices/{IV0}/pdf", ADMIN, params={"inline": "true"}, raw=True)[1][:4] == b"%PDF"
      and call("GET", f"/billing/invoices/{IV0}/pdf", PRIYA, raw=True)[0] == 403)
check("a finalised bill takes no more lines (409)", ol(BILLER, bl[0]["id"], other)[0] == 409)
check("finalising twice refused (409)", fin(ADMIN, bl[0]["id"])[0] == 409)
# two people finalise the second bill at the same moment: one invoice
res = []
ths = [threading.Thread(target=lambda: res.append(fin(ADMIN, bl[1]["id"])[0])) for _ in range(2)]
[t.start() for t in ths]; [t.join() for t in ths]
check("two finalise calls at once: one succeeds, one invoice, one number", sorted(res) == [200, 409]
      and len([q for q in qlist() if q["rentalBillId"] == bl[1]["id"]]) == 1 and maxinv() == n0 + 2, res)
v1 = bill(bl[1]["id"])[1]
check("second invoice charges extra hours and diesel of the month before", {"RENT", "DIESEL"} <= set(kinds(v1)) and v1["invoice"] is not None
      and float(call("GET", f"/quotations/{v1['invoice']['id']}", ADMIN)[1]["total"]) == float(v1["total"]), v1)
check("a reading a final bill was worked out from cannot be deleted (409)", rdel(ADMIN, BL, readings(BL)[0]["id"])[0] == 409 and readings(BL)[0]["locked"] is True)
check("a diesel fill on a final bill cannot be deleted (409)", fdel(ADMIN, BL, fills(BL)[0]["id"])[0] == 409 and fills(BL)[0]["locked"] is True)
dsp = rget(BL)["dispatch"]
dbody = {**hbody, "at": dsp["at"], "hourMeter": dsp["hourMeter"], "fuelPercent": dsp["fuelPercent"]}
check("dispatch meter or date cannot be corrected once a bill is final (409)", ho(ADMIN, BL, "dispatch", {**dbody, "hourMeter": 990})[0] == 409
      and ho(ADMIN, BL, "dispatch", {**dbody, "at": ago(44)})[0] == 409)
check("other dispatch details can still be corrected", ho(ADMIN, BL, "dispatch", {**dbody, "notes": "Cable returned later"})[0] == 200)
check("billing start and operator charge are frozen once a bill is final (409)", bs(ADMIN, BL, {"billedUpTo": iso(E0), "billedUpToMeter": 1400})[0] == 409
      and opc(ADMIN, BL, 5000)[0] == 409)
fuel(PRIYA, BL, entryDate=iso(D45), litres=10, rate=90)
ho(ADMIN, BL, "return", {**hbody, "at": ago(0), "hourMeter": 1500, "fuelPercent": 80}); hphoto(ADMIN, BL, "return"); hdone(ADMIN, BL, "return")
late = [l for b in bills(BL) if b["status"] == "DRAFT" for l in ln(bill(b["id"])[1], "DIESEL") if float(l["amount"]) == 900]
check("a fill entered late is charged once, on a bill that is still open", len(late) == 1, [bill(b["id"])[1]["lines"] for b in bills(BL)])
# month end without a reading
dy0 = bills(DY)[0]["id"]
check("no month-end reading: finalise refused naming the genset and the window (409)", (lambda r: r[0] == 409 and "DG-P6" in r[1].get("message", "")
      and "reading" in r[1].get("message", ""))(fin(BILLER, dy0)))
check("administrator cannot finalise either while there is no later reading (409)", fin(ADMIN, dy0, {"lateReadingReason": "Site was closed"})[0] == 409)
if td > mend(D45) + _dt.timedelta(days=5):
    rd(PRIYA, DY, takenAt=ago(0), hourMeter=560)
    check("a reading after the window does not unblock an ordinary user (409)", fin(BILLER, dy0)[0] == 409)
    check("administrator must give a reason to use the later reading", msg(fin(ADMIN, dy0), "reason"))
    s, v = fin(ADMIN, dy0, {"lateReadingReason": "Site was closed over the month end"})
    check("administrator finalises with the later reading and the reason is kept", s == 200 and v["bill"]["lateReadingReason"] == "Site was closed over the month end"
          and float(v["bill"]["hoursRun"]) == 360 and float(v["bill"]["closingMeter"]) == 560 and v["invoice"] is not None, (s, v))
# a contract with nothing to charge at the end; closing; reopening
NM = onrent("DG-P8", 0, 100, hoursIncluded=None, extraHourRate=None, transportCharge=None)
ho(ADMIN, NM, "return", {**hbody, "at": ago(0), "hourMeter": 100, "fuelPercent": 80}); hphoto(ADMIN, NM, "return"); hdone(ADMIN, NM, "return")
nb = bills(NM)
check("returned the same day: one day of rent and an empty final bill", len(nb) == 2 and nb[1]["finalBill"] is True and float(nb[0]["subtotal"]) == shr(85000, (td, td))
      and float(nb[1]["subtotal"]) == 0 and bill(nb[1]["id"])[1]["lines"] == [], nb)
check("contract cannot be closed before its bills are final (409)", (lambda r: r[0] == 409 and "bill" in r[1].get("message", "").lower())(call("POST", f"/rentals/{NM}/close", ADMIN)))
n1 = maxinv()
s, vn = fin(ADMIN, nb[0]["id"])
NIV = vn["invoice"]["id"]
check("final bill cannot be finalised before the rent bill (order holds)", s == 200 and invno(vn["invoice"]["refNo"]) == n1 + 1)
s, vf = fin(ADMIN, nb[1]["id"])
check("final bill with nothing to charge is finalised without an invoice", s == 200 and vf["bill"]["status"] == "FINAL" and vf["invoice"] is None and maxinv() == n1 + 1, (s, vf))
check("reopening is for administrators (403)", reopen(BILLER, nb[1]["id"])[0] == 403)
check("only the latest finalised bill can be reopened (409)", reopen(ADMIN, nb[0]["id"])[0] == 409)
check("reopening needs a reason", msg(reopen(ADMIN, nb[1]["id"], " "), "reason"))
check("another company cannot reopen our bill (404)", reopen(OTHER_T, nb[1]["id"])[0] == 404)
s, v = reopen(ADMIN, nb[1]["id"])
check("final bill reopened", s == 200 and v["bill"]["status"] == "DRAFT")
s, v = reopen(ADMIN, nb[0]["id"])
check("rent bill reopened: its invoice is gone and the bill is a draft again", s == 200 and v["bill"]["status"] == "DRAFT" and v["invoice"] is None
      and call("GET", f"/quotations/{NIV}", ADMIN)[0] == 404, (s, v))
s, vn = fin(ADMIN, nb[0]["id"])
check("finalised again: a new number, the old one is not used again", s == 200 and invno(vn["invoice"]["refNo"]) == n1 + 2, (s, vn.get("invoice") if s == 200 else vn))
check("bills final again and contract closed", fin(ADMIN, nb[1]["id"])[0] == 200 and call("POST", f"/rentals/{NM}/close", ADMIN)[0] == 200)
check("nothing is reopened on a closed contract (409)", reopen(ADMIN, nb[1]["id"])[0] == 409)

print("\n== Payments and credits")
pay = lambda t, iid, **b: call("POST", f"/billing/invoices/{iid}/payments", t, b)
refund = lambda t, iid, **b: call("POST", f"/billing/invoices/{iid}/refunds", t, b)
ledger = lambda iid, t=None: call("GET", f"/billing/invoices/{iid}/payments", t or ADMIN)[1]
bal = lambda iid: float(ledger(iid)["money"]["balance"])
pdel = lambda t, pid: call("DELETE", f"/billing/payments/{pid}", t)
qrow = lambda iid: next(q for q in qlist() if q["id"] == iid)
T0 = float(call("GET", f"/quotations/{IV0}", ADMIN)[1]["total"])
aquote = next(q for q in qlist() if q["docType"] == "QUOTATION")
aprof = next((q for q in qlist() if q["docType"] == "PROFORMA"), None)
check("a new invoice is unpaid with its whole total outstanding", ledger(IV0)["money"]["status"] == "UNPAID" and bal(IV0) == T0 and qrow(IV0)["payStatus"] == "UNPAID"
      and float(qrow(IV0)["balance"]) == T0, ledger(IV0))
check("payment against a quotation or a proforma refused", msg(pay(BILLER, aquote["id"], amount=100), "tax invoice")
      and (aprof is None or msg(pay(BILLER, aprof["id"], amount=100), "tax invoice")))
check("payment of nothing refused", msg(pay(BILLER, IV0, amount=0, tdsAmount=0), "Amount"))
check("negative amount or TDS refused", msg(pay(BILLER, IV0, amount=-5), "Amount") and msg(pay(BILLER, IV0, amount=100, tdsAmount=-1), "TDS"))
check("amount with three decimals refused", msg(pay(BILLER, IV0, amount=100.125), "Amount"))
check("payment dated in the future refused", msg(pay(BILLER, IV0, amount=100, date=iso(td + _dt.timedelta(days=3))), "future"))
check("payment above the balance refused (409)", pay(BILLER, IV0, amount=T0 + 1)[0] == 409 and pay(BILLER, IV0, amount=T0, tdsAmount=0.01)[0] == 409)
check("BILLING:VIEW alone cannot record a payment (403); no billing right (403); another company (404)", pay(VIKRAM, IV0, amount=100)[0] == 403
      and pay(PRIYA, IV0, amount=100)[0] == 403 and pay(OTHER_T, IV0, amount=100)[0] == 404 and call("GET", f"/billing/invoices/{IV0}/payments", OTHER_T)[0] == 404)
IV1 = bill(bills(BL)[1]["id"])[1]["invoice"]["id"]
T1 = float(call("GET", f"/quotations/{IV1}", ADMIN)[1]["total"])
s, _ = pay(BILLER, IV1, amount=10000, mode="NEFT", reference="UTR 4455", note="Part payment", date=iso(td))
m1 = ledger(IV1)
check("part payment: status and balance follow", s == 200 and m1["money"]["status"] == "PART" and round(float(m1["money"]["balance"]), 2) == round(T1 - 10000, 2)
      and m1["payments"][0]["mode"] == "NEFT" and m1["payments"][0]["userName"] == "Sneha Joshi" and qrow(IV1)["payStatus"] == "PART", (s, m1))
rest = (Dc(str(T1)) - Dc("10000") - Dc("1234.56"))
s, _ = pay(BILLER, IV1, amount=float(rest), tdsAmount=1234.56, reference="UTR 4490")
check("amount plus TDS to the paisa settles the invoice", s == 200 and ledger(IV1)["money"]["status"] == "PAID" and bal(IV1) == 0 and float(ledger(IV1)["money"]["settled"]) == T1
      and qrow(IV1)["payStatus"] == "PAID", ledger(IV1))
check("nothing more can be paid on a settled invoice (409)", pay(BILLER, IV1, amount=1)[0] == 409)
res = []
ths = [threading.Thread(target=lambda: res.append(pay(BILLER, IV0, amount=T0)[0])) for _ in range(2)]
[t.start() for t in ths]; [t.join() for t in ths]
check("two payments of the whole balance at once: one is taken", sorted(res) == [200, 409] and bal(IV0) == 0 and len(ledger(IV0)["payments"]) == 1, res)
# sale invoices take payments too, and are then protected
SI = sale["id"]
sq = call("GET", f"/quotations/{SI}", ADMIN)[1]
s, _ = pay(BILLER, SI, amount=100, mode="Cash")
check("payment against a sale invoice", s == 200 and qrow(SI)["payStatus"] == "PART" and round(float(qrow(SI)["balance"]), 2) == round(float(sq["total"]) - 100, 2), (s, qrow(SI)))
check("an invoice with payments cannot be deleted (409)", (lambda r: r[0] == 409 and "payment" in r[1].get("message", "").lower())(call("DELETE", f"/quotations/{SI}", ADMIN)))
check("a sale invoice cannot be edited below what is settled (409)", call("PUT", f"/quotations/{SI}", ADMIN,
      {**sq, "items": [{"sno": 1, "equipment": "Small item", "qty": 1, "unitPrice": 10, "uom": "nos"}]})[0] == 409)
check("an invoice with payments cannot become another kind of document (409)", call("PUT", f"/quotations/{SI}", ADMIN, {**sq, "docType": "QUOTATION"})[0] == 409)
check("a sale invoice with payments can still be edited above the settled amount", call("PUT", f"/quotations/{SI}", ADMIN, {**sq, "poNo": "PO-7781"})[0] == 200
      and call("GET", f"/quotations/{SI}", ADMIN)[1]["poNo"] == "PO-7781" and float(call("GET", f"/quotations/{SI}", ADMIN)[1]["settled"]) == 100)
plist = lambda **p: call("GET", "/billing/payments", ADMIN, params=p)[1]
check("payments list: all, by invoice number, by customer", len(plist()) >= 4 and {x["invoiceRef"] for x in plist(q=sq["refNo"])} == {sq["refNo"]}
      and all(x["customerId"] == cmetro["id"] for x in plist(customerId=cmetro["id"])) and call("GET", "/billing/payments", PRIYA)[0] == 403)
SP = ledger(SI)["payments"][0]["id"]
check("deleting a payment is for administrators (403); another company (404)", pdel(BILLER, SP)[0] == 403 and pdel(OTHER_T, SP)[0] == 404)
check("administrator deletes the payment; the invoice is unpaid again", pdel(ADMIN, SP)[0] in (200, 204) and qrow(SI)["payStatus"] == "UNPAID" and ledger(SI)["payments"] == [])
# deposit kept against an invoice
DP = onrent("DG-P9", 0, 300, hoursIncluded=None, extraHourRate=None)
dep(ADMIN, DP, {"type": "RECEIVED", "amount": 50000})
s, vd = fin(ADMIN, bills(DP)[0]["id"])
IVD = vd["invoice"]["id"]; TD = Dc(str(vd["total"]))
pay(BILLER, IVD, amount=float(TD - Dc("6000")))
check("deposit adjusted against another contract's invoice refused", msg(dep(ADMIN, DP, {"type": "ADJUSTED", "amount": 1000, "invoiceId": IV1}), "invoice"))
check("deposit refund cannot name an invoice", msg(dep(ADMIN, DP, {"type": "REFUNDED", "amount": 1000, "invoiceId": IVD}), "invoice"))
check("deposit adjusted above the invoice balance refused (409)", dep(ADMIN, DP, {"type": "ADJUSTED", "amount": 7000, "invoiceId": IVD})[0] == 409)
s, d = dep(PRIYA, DP, {"type": "ADJUSTED", "amount": 5000, "invoiceId": IVD, "note": "Kept against December rent"})
check("deposit adjusted against the invoice settles it by that much", s == 200 and held(DP) == 45000 and bal(IVD) == 1000
      and [x["source"] for x in ledger(IVD)["payments"]] == ["MANUAL", "DEPOSIT"], (s, ledger(IVD)))
DE = [e for e in rget(DP)["deposits"] if e["type"] == "ADJUSTED"][0]["id"]
check("deleting the deposit entry removes its payment", call("DELETE", f"/rentals/{DP}/deposits/{DE}", ADMIN)[0] == 200 and held(DP) == 50000 and bal(IVD) == 6000
      and len(ledger(IVD)["payments"]) == 1)
dep(ADMIN, DP, {"type": "ADJUSTED", "amount": 5000, "invoiceId": IVD})
DPAY = [x for x in ledger(IVD)["payments"] if x["source"] == "DEPOSIT"][0]["id"]
check("deleting the payment removes its deposit entry", pdel(ADMIN, DPAY)[0] in (200, 204) and held(DP) == 50000 and bal(IVD) == 6000
      and not [e for e in rget(DP)["deposits"] if e["type"] == "ADJUSTED"])
check("deposit refund while an invoice is unpaid is refused for an ordinary user, naming the invoice (409)", (lambda r: r[0] == 409
      and vd["invoice"]["refNo"] in r[1].get("message", ""))(dep(PRIYA, DP, {"type": "REFUNDED", "amount": 1000})))
check("administrator can refund all the same", dep(ADMIN, DP, {"type": "REFUNDED", "amount": 1000})[0] == 200 and held(DP) == 49000)
# early return after the month was invoiced: rent credit, then money back
ER = onrent("DG-P10", 0, 500, hoursIncluded=None, extraHourRate=None, transportCharge=None)
s, ve = fin(ADMIN, bills(ER)[0]["id"])
IVE = ve["invoice"]["id"]; TE = Dc(str(ve["total"]))
pay(BILLER, IVE, amount=float(TE))
ho(ADMIN, ER, "return", {**hbody, "at": ago(0), "hourMeter": 500, "fuelPercent": 80}); hphoto(ADMIN, ER, "return"); hdone(ADMIN, ER, "return")
EF = bills(ER)[-1]["id"]
net = Dc(str(shr(85000, (td, mend(td))))) - Dc(str(shr(85000, (td, td))))
gross = net + (net * Dc("0.18")).quantize(Dc("0.01"), ROUND_HALF_UP)
if td < mend(td):
    check("final bill shows the rent credit it will give", float(bill(EF)[1]["bill"]["creditPreview"]) == float(gross), (bill(EF)[1]["bill"], gross))
    check("no credit before the final bill is final", bal(IVE) == 0)
    s, v = fin(ADMIN, EF)
    lg = ledger(IVE)
    check("finalising the final bill credits the unused days with their GST: the customer is in credit", s == 200 and v["invoice"] is None
          and float(lg["money"]["balance"]) == -float(gross) and lg["money"]["status"] == "CREDIT" and lg["payments"][-1]["source"] == "RENT_CREDIT"
          and "early return" in lg["payments"][-1]["note"] and f"{(mend(td) - td).days} days" in lg["payments"][-1]["note"].replace("1 day)", "1 days)"), (s, lg))
    check("refund cannot exceed the credit (409)", refund(BILLER, IVE, amount=float(gross) + 1)[0] == 409)
    check("refund needs BILLING:CREATE (403)", refund(VIKRAM, IVE, amount=10)[0] == 403)
    s, _ = refund(BILLER, IVE, amount=float(gross), mode="NEFT", reference="UTR 9001")
    check("refund of the credit brings the invoice back to settled", s == 200 and bal(IVE) == 0 and ledger(IVE)["money"]["status"] == "PAID"
          and ledger(IVE)["payments"][-1]["source"] == "REFUND")
    check("no refund where nothing is in credit (409)", refund(BILLER, IVE, amount=1)[0] == 409 and refund(BILLER, IV1, amount=1)[0] == 409)
    check("final bill cannot be reopened once its credit was refunded (409)", (lambda r: r[0] == 409 and "refund" in r[1].get("message", "").lower())(reopen(ADMIN, EF)))
    check("a rent credit is removed only by reopening its bill (409)", pdel(ADMIN, [x for x in ledger(IVE)["payments"] if x["source"] == "RENT_CREDIT"][0]["id"])[0] == 409)
    pdel(ADMIN, ledger(IVE)["payments"][-1]["id"])
    check("after the refund entry is deleted the final bill reopens and the credit goes", reopen(ADMIN, EF)[0] == 200 and bal(IVE) == 0
          and [x["source"] for x in ledger(IVE)["payments"]] == ["MANUAL"])
    check("an invoice with payments keeps its bill from being reopened (409)", (lambda r: r[0] == 409 and "payment" in r[1].get("message", "").lower())(reopen(ADMIN, bills(ER)[0]["id"])))
    check("finalised again: the credit is given again, once", fin(ADMIN, EF)[0] == 200 and bal(IVE) == -float(gross)
          and len([x for x in ledger(IVE)["payments"] if x["source"] == "RENT_CREDIT"]) == 1)
# return entered late, dated back across a month end: every month invoiced beyond it is credited
if D45 + _dt.timedelta(days=1) <= mend(D45) and len(PS) == 2:
    BD = onrent("DG-P11", 45, 800, hoursIncluded=None, extraHourRate=None, transportCharge=None)
    check("both months invoiced", finall(BD) and len(bills(BD)) == 2)
    ho(ADMIN, BD, "return", {**hbody, "at": ago(44), "hourMeter": 800, "fuelPercent": 80}); hphoto(ADMIN, BD, "return")
    check("return dated back into the first month accepted", hdone(ADMIN, BD, "return")[0] == 200)
    bb = bills(BD)
    R44 = D45 + _dt.timedelta(days=1)
    n0c = Dc(str(shr(85000, PS[0]))) - Dc(str(shr(85000, (D45, R44))))
    g0 = n0c + (n0c * Dc("0.18")).quantize(Dc("0.01"), ROUND_HALF_UP)
    g1 = Dc("85000") + Dc("15300")
    check("both invoiced months stay, the final bill is for the two days on rent", [(b["periodFrom"], b["periodTo"], b["finalBill"], b["status"]) for b in bb]
          == [(iso(D45), iso(PS[0][1]), False, "FINAL"), (iso(D45), iso(R44), True, "DRAFT"), (iso(PS[1][0]), iso(PS[1][1]), False, "FINAL")], bb)
    check("credit preview covers the rest of the first month and the whole second month", float(bill(bb[1]["id"])[1]["bill"]["creditPreview"]) == float(g0 + g1), bill(bb[1]["id"])[1]["bill"])
    check("two credits written, one per invoice; rent invoiced less credits equals rent for the days on rent", fin(ADMIN, bb[1]["id"])[0] == 200
          and bal(bill(bb[0]["id"])[1]["invoice"]["id"]) == float(Dc(str(bb[0]["total"])) - g0) and bal(bill(bb[2]["id"])[1]["invoice"]["id"]) == 0
          and abs(float(Dc(str(bb[0]["total"])) - g0) - float((lambda u: u + (u * Dc("0.18")).quantize(Dc("0.01"), ROUND_HALF_UP))(Dc(str(shr(85000, (D45, R44))))))) <= 0.011,
          (ledger(bill(bb[0]["id"])[1]["invoice"]["id"]), ledger(bill(bb[2]["id"])[1]["invoice"]["id"])))
    check("contract with credits closes", call("POST", f"/rentals/{BD}/close", ADMIN)[0] == 200)

print("\n== Dues and statement")
dues = lambda t=None, **p: call("GET", "/billing/dues", t or ADMIN, params=p)
s, du = dues()
rowsum = lambda rows: round(sum(float(r["balance"]) for r in rows), 2)
check("dues list: every invoice with something open, and their sum", s == 200 and all(float(r["balance"]) != 0 for r in du["rows"])
      and round(float(du["totalBalance"]), 2) == rowsum(du["rows"]) and len(du["rows"]) >= 3, (s, du if s != 200 else du["totalBalance"]))
dref = {r["invoiceId"]: r for r in du["rows"]}
check("a settled invoice is not on the dues list; an unpaid sale invoice is, without a contract", IV1 not in dref and IV0 not in dref and SI in dref
      and dref[SI]["rentInvoice"] is False and dref[SI]["contractRef"] is None and float(dref[SI]["balance"]) == float(sq["total"]), dref.get(SI))
check("a rent invoice on the dues list names its contract", IVD in dref and dref[IVD]["rentInvoice"] is True and dref[IVD]["contractRef"] == rget(DP)["contract"]["refNo"]
      and float(dref[IVD]["balance"]) == 6000, dref.get(IVD))
bk = du["buckets"]
check("ageing buckets add up to what is owed; credits are shown apart", round(sum(float(bk[k]) for k in ("notDue", "d1_30", "d31_60", "d61_90", "over90")), 2)
      == round(sum(float(r["balance"]) for r in du["rows"] if float(r["balance"]) > 0), 2)
      and round(float(du["credit"]), 2) == round(-sum(float(r["balance"]) for r in du["rows"] if float(r["balance"]) < 0), 2), (bk, du["credit"]))
if td < mend(td):
    check("an invoice in credit shows on the dues list with a negative balance", IVE in dref and float(dref[IVE]["balance"]) == -float(gross), dref.get(IVE))
sq2 = call("GET", f"/quotations/{SI}", ADMIN)[1]
call("PUT", f"/quotations/{SI}", ADMIN, {**sq2, "dueDate": iso(td - _dt.timedelta(days=40))})
du2 = dues()[1]
r40 = next(r for r in du2["rows"] if r["invoiceId"] == SI)
check("an invoice 40 days past its due date is in the 31 to 60 days bucket", r40["daysOverdue"] == 40 and float(du2["buckets"]["d31_60"]) >= float(r40["balance"])
      and float(du2["buckets"]["d31_60"]) - float(bk["d31_60"]) == float(r40["balance"]), (r40, du2["buckets"], bk))
ov = dues(overdueOnly="true")[1]
check("overdue only: just the invoices past their due date", SI in {r["invoiceId"] for r in ov["rows"]} and all(r["daysOverdue"] > 0 for r in ov["rows"])
      and round(float(ov["totalBalance"]), 2) == rowsum(ov["rows"]), ov)
check("dues by customer and by invoice number", all(r["customerId"] == cmetro["id"] for r in dues(customerId=cmetro["id"])[1]["rows"])
      and SI in [r["invoiceId"] for r in dues(q=sq["refNo"])[1]["rows"]] and all(sq["refNo"] in r["refNo"] for r in dues(q=sq["refNo"])[1]["rows"])
      and dues(q="no such invoice anywhere")[1]["rows"] == [])
cput(duesFromDate=iso(td + _dt.timedelta(days=1)))
check("invoices dated before the dues-from date are left out", dues()[1]["rows"] == [] and float(dues()[1]["totalBalance"]) == 0)
cput(duesFromDate=iso(td - _dt.timedelta(days=400)))
check("and are back when the date is moved back", round(float(dues()[1]["totalBalance"]), 2) == round(float(du2["totalBalance"]), 2))
check("dues: no billing right (403); another company sees none of ours", dues(PRIYA)[0] == 403 and dues(OTHER_T)[1]["rows"] == [])
stmt = lambda cid, t=None, **p: call("GET", f"/customers/{cid}/statement", t or ADMIN, params=p)
check("a bill row carries what is still open on its invoice", bills(DP)[0]["payStatus"] == "PART" and float(bills(DP)[0]["balance"]) == 6000
      and [b["payStatus"] for b in bills(FU) if b["status"] == "DRAFT"][:1] == [None], bills(DP)[0])
s, st = stmt(cmetro["id"])
fy = _dt.date(td.year if td.month >= 4 else td.year - 1, 4, 1)
tot = lambda k: sum(float(r[k] or 0) for r in st["rows"])
check("statement: this financial year by default, running balance adds up", s == 200 and st["from"] == iso(fy) and st["to"] == iso(td)
      and round(float(st["closing"]), 2) == round(float(st["opening"]) + tot("debit") - tot("credit") - tot("tds"), 2)
      and round(float(st["rows"][-1]["balance"]), 2) == round(float(st["closing"]), 2), (s, st if s != 200 else (st["opening"], st["closing"])))
check("statement closing balance equals the customer's dues", round(float(st["closing"]), 2) == rowsum(dues(customerId=cmetro["id"])[1]["rows"]), st["closing"])
skinds = {r["kind"] for r in st["rows"]}
check("statement shows invoices, payments with TDS and deposit settlements", {"INVOICE", "PAYMENT"} <= skinds and any(float(r["tds"] or 0) == 1234.56 for r in st["rows"])
      and any(r["ref"] == vd["invoice"]["refNo"] and r["kind"] == "INVOICE" and float(r["debit"]) == float(TD) for r in st["rows"]), skinds)
if td < mend(td):
    check("statement shows the rent credit with the days it covers", any(r["kind"] == "RENT_CREDIT" and "early return" in r["description"] and float(r["credit"]) == float(gross)
          for r in st["rows"]), [r for r in st["rows"] if r["kind"] == "RENT_CREDIT"])
heldsum = round(sum(float(r["depositHeld"]) for r in call("GET", "/rentals", ADMIN)[1] if r["customerId"] == cmetro["id"] and r["status"] != "CLOSED"), 2)
check("statement shows the deposit held apart from the balance", round(float(st["depositHeld"]), 2) == heldsum and heldsum >= 49000, (st["depositHeld"], heldsum))
s, st2 = stmt(cmetro["id"], **{"from": iso(td + _dt.timedelta(days=2)), "to": iso(td + _dt.timedelta(days=3))})
check("a later date range carries everything in its opening balance", s == 200 and st2["rows"] == [] and float(st2["opening"]) == float(st["closing"]) == float(st2["closing"]), st2)
check("statement range must be in order", msg(stmt(cmetro["id"], **{"from": iso(td), "to": iso(td - _dt.timedelta(days=5))}), "From"))
check("statement: no billing right (403); another company's customer (404)", stmt(cmetro["id"], PRIYA)[0] == 403 and stmt(cmetro["id"], OTHER_T)[0] == 404)
check("statement PDF downloads; needs the billing right", call("GET", f"/customers/{cmetro['id']}/statement/pdf", ADMIN, raw=True)[1][:4] == b"%PDF"
      and call("GET", f"/customers/{cmetro['id']}/statement/pdf", PRIYA, raw=True)[0] == 403)
s, todo = call("GET", "/billing/todo", ADMIN)
check("to do: draft bills, contracts without a recent reading, contracts without a billing start", s == 200
      and {b["id"] for b in bills(FU) if b["status"] == "DRAFT"} <= {b["id"] for b in todo["drafts"]} and FU in {r["contractId"] for r in todo["readingsOverdue"]}
      and DP not in {r["contractId"] for r in todo["readingsOverdue"]} and todo["billingStartMissing"] == [], (s, todo if s != 200 else list(todo)))
fur = next(r for r in todo["readingsOverdue"] if r["contractId"] == FU)
check("a contract without a reading says since when", fur["days"] == 40 and fur["gensetCode"] == "DG-P3" and fur["lastReading"] == iso(td - _dt.timedelta(days=40)), fur)
s, db = call("GET", "/dashboard/billing", ADMIN)
check("dashboard figures for billing", s == 200 and db["draftBills"] == len(todo["drafts"]) and db["readingsOverdue"] == len(todo["readingsOverdue"])
      and round(float(db["overdueAmount"]), 2) == rowsum(ov["rows"]), (s, db))
res = []
ths = [threading.Thread(target=lambda u=u: res.append(call("GET", u, ADMIN)[0])) for u in ["/billing/todo", "/billing/bills", "/dashboard/billing", "/billing/bills"] * 6]
[t.start() for t in ths]; [t.join() for t in ths]
check("to-do, bill list and dashboard read at the same moment all answer (no deadlock)", res.count(200) == len(ths), res)
check("to do and dashboard figures need the billing right (403)", call("GET", "/billing/todo", PRIYA)[0] == 403 and call("GET", "/dashboard/billing", PRIYA)[0] == 403)

print("\n== Review fixes")
gid.update({g["code"]: g["id"] for g in [mkg("DG-R1"), mkg("DG-R2"), mkg("DG-R3"), mkg("DG-R4")]})
at_day = lambda d, h=18: _dt.datetime.combine(d, _dt.time(h, 0)).isoformat()
# a read that waits on the contract while the bill is finalised must not turn it back into a draft
RC = onrent("DG-R1", 45, 1000, hoursIncluded=None, extraHourRate=None, transportCharge=None)
for b in [b for b in bills(RC) if b["status"] == "DRAFT"][:2]:
    out = []
    rd_ths = [threading.Thread(target=lambda u=u: out.append(call("GET", u, ADMIN)[0])) for u in [f"/billing/bills/{b['id']}", "/billing/todo", f"/rentals/{RC}"] * 5]
    [t.start() for t in rd_ths]
    fr = fin(ADMIN, b["id"])
    [t.join() for t in rd_ths]
    v = bill(b["id"])[1]
    check("a finalise racing reads of the same bill stays final, with its one invoice", fr[0] == 200 and v["bill"]["status"] == "FINAL" and v["invoice"] is not None
          and v["invoice"]["id"] == fr[1]["invoice"]["id"] and set(out) == {200}, (fr[0], v["bill"]["status"], v.get("invoice"), out))
if D45 + _dt.timedelta(days=1) <= mend(D45) and len(PS) == 2:
    # metered, month basis: the second bill has invoiced the first month's hours; a return dated back into the first month is refused
    RM = onrent("DG-R2", 45, 1000, hoursIncluded=300, extraHourRate=250, transportCharge=None)
    rd(ADMIN, RM, takenAt=at_day(E0), hourMeter=1400)
    s, r = rd(ADMIN, RM, takenAt=ago(0, 2), hourMeter=15400)
    s2, r2 = rd(ADMIN, RM, takenAt=ago(0, 1), hourMeter=1540)
    check("a reading below a mistyped one says to delete the mistyped one, not to record a meter replacement", s == 200 and s2 == 400
          and "delete" in r2.get("message", "").lower() and "replaced" not in r2.get("message", "").lower(), r2)
    rdel(ADMIN, RM, r["id"] if isinstance(r, dict) and "id" in r else readings(RM)[-1]["id"])
    check("metered month bills finalised", finall(RM) and all(b["status"] == "FINAL" for b in bills(RM)), bills(RM))
    r = ho(ADMIN, RM, "return", {**hbody, "at": at_day(E0, 20), "hourMeter": 1400, "fuelPercent": 80})
    check("metered: a return dated before the month whose hours are already invoiced is refused, naming the bill to reopen", r[0] == 409 and "reopen" in r[1].get("message", "").lower(), r)
    # day basis: the first period is invoiced for every day; a return dated inside it is refused
    RY = onrent("DG-R3", 45, 200, rentBasis="DAY", rentAmount=3000, hoursIncluded=None, extraHourRate=None, transportCharge=None)
    prep(ADMIN)
    yb = [b for b in bills(RY) if b["periodTo"] == iso(PS[0][1])]
    check("day basis first period finalised", len(yb) == 1 and finall(RY) is not False and bill(yb[0]["id"])[1]["bill"]["status"] == "FINAL", bills(RY))
    r = ho(ADMIN, RY, "return", {**hbody, "at": ago(44), "hourMeter": 300, "fuelPercent": 80})
    check("day basis: a return dated inside a period already invoiced is refused, naming the bill to reopen", r[0] == 409 and "reopen" in r[1].get("message", "").lower(), r)
    # month basis: a bill finalised after the return was worked out from it; the return can then no longer be corrected
    RT = onrent("DG-R4", 45, 500, hoursIncluded=None, extraHourRate=None, transportCharge=None)
    first = [b for b in bills(RT) if b["periodFrom"] == iso(PS[0][0])][0]
    fin(ADMIN, first["id"])
    s, rr = rd(ADMIN, RT, takenAt=ago(3), hourMeter=520)
    ho(ADMIN, RT, "return", {**hbody, "at": ago(2), "hourMeter": 530, "fuelPercent": 80}); hphoto(ADMIN, RT, "return")
    check("returned", hdone(ADMIN, RT, "return")[0] == 200)
    rid = readings(RT)[-1]["id"]
    check("after the genset is back only an administrator deletes a reading (403 for its author)", rdel(BILLER, RT, rid)[0] in (403,))
    check("administrator deletes a site reading no bill used after the genset is back", rdel(ADMIN, RT, rid)[0] == 200 and readings(RT) == [], readings(RT))
    cut = [b for b in bills(RT) if not b["finalBill"] and b["status"] == "DRAFT"]
    check("the month cut at the return is finalised after the return", len(cut) == 1 and fin(ADMIN, cut[0]["id"])[0] == 200, bills(RT))
    r = ho(ADMIN, RT, "return", {**hbody, "at": ago(0, 1), "hourMeter": 530, "fuelPercent": 80})
    check("a return used by a bill finalised after it cannot be corrected until that bill is reopened", r[0] == 409 and "reopen" in r[1].get("message", "").lower(), r)
# invoices dated before the dues-from date carry no pay status
cput(duesFromDate=iso(td + _dt.timedelta(days=1)))
check("an invoice dated before the dues-from date shows no pay status in the list or on its page", qrow(SI)["payStatus"] is None
      and call("GET", f"/quotations/{SI}", ADMIN)[1].get("payStatus") is None, (qrow(SI)["payStatus"], call("GET", f"/quotations/{SI}", ADMIN)[1].get("payStatus")))
cput(duesFromDate=iso(td - _dt.timedelta(days=400)))
# a sale invoice without a due date ages from its invoice date
s, nq = quote(ADMIN, "Late Payer Ltd", "Bhosari", 5, [("Panel", "540W", "Waaree", 1, 10000, None)])
okay(nq["id"])
s, nInv = call("POST", f"/quotations/{nq['id']}/convert", ADMIN, params={"type": "INVOICE"})
body = call("GET", f"/quotations/{nInv['id']}", ADMIN)[1]
body.update({"quoteDate": iso(td - _dt.timedelta(days=40)), "dueDate": None})
s, up = call("PUT", f"/quotations/{nInv['id']}", ADMIN, body)
row = next((r for r in dues()[1]["rows"] if r["invoiceId"] == nInv["id"]), None)
check("a sale invoice without a due date counts days overdue from its invoice date", s == 200 and row is not None and row["daysOverdue"] == 40, (s, row))

# ---------------------------------------------------------------- cover letter of one quotation
print("\n== Cover letter of a quotation")
base_q = {"clientName": "Letter Test", "businessLine": "SOLAR", "capacityKw": 10, "gstPercent": 8.9, "items": [], "sections": []}
s, lq = call("POST", "/quotations", ADMIN, {**base_q, "letterText": own_letter})
check("quotation keeps its own cover letter", s == 200 and lq["letterText"] == own_letter, (s, lq))
s, lc = call("POST", f"/quotations/{lq['id']}/clone", ADMIN)
check("duplicated quotation has the same cover letter", s == 200 and lc["letterText"] == own_letter, (s, lc))
s, up = call("PUT", f"/quotations/{lq['id']}", ADMIN, {**lq, "letterText": ""})
check("clearing it goes back to the built-in letter", s == 200 and up["letterText"] is None, (s, up))
check("quotation cover letter over 5000 characters refused", call("POST", "/quotations", ADMIN, {**base_q, "letterText": "x" * 5001})[0] == 400)
for x in (lc, lq): call("DELETE", f"/quotations/{x['id']}", ADMIN)

ok = sum(1 for r in results if r[0]); bad = [r for r in results if not r[0]]
print(f"\n{ok}/{len(results)} checks passed")
for r in bad: print("FAILED:", r[1], r[2])
sys.exit(1 if bad else 0)
