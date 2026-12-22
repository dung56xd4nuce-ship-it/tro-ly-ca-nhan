#!/usr/bin/env python3
"""Xuất dữ liệu tra mã căn cho app Trợ Lý Cá Nhân từ artifact "Mặt bằng DA2 PK1-5".

Cho chính trang mặt bằng tính kết quả (kể cả nhà thầu PK2 theo lô và các sửa tay) rồi mới xuất,
nên app luôn khớp với mặt bằng. Không xuất giá trị, số hợp đồng và thông tin bán hàng.

  python3 -I tools/xuat_mat_bang.py index.html live.txt sua.txt mat-bang.json [viet-tat.json]
viet-tat.json: các nhóm tên gọi của cùng nhà thầu, chữ thường không dấu, vd [["ten day du", "tdd"]].
live.txt, sua.txt: kết quả db_query (as_file) của hai bộ "live" và "sua", mỗi dòng một JSON.
Cần: playwright (chromium) và npm (tải thư viện xlsx).
"""
import datetime, glob, json, os, subprocess, sys, tempfile
from playwright.sync_api import sync_playwright

XLSX = "xlsx@0.18.5"
STUB = """(d => { const snap = a => ({ metadata: { fromCache: false }, docs: a.map(x => ({ id: x.id, data: () => x.data })) });
  window.claude = { use: n => n === 'db' ? Promise.resolve({ collection: c => ({ onSnapshot: f => setTimeout(() => { f(snap(d[c] || [])); window['__' + c] = 1; }, 0) }),
    doc: () => ({ set: () => Promise.resolve(), delete: () => Promise.resolve() }) }) : Promise.resolve(null) }; })"""
PULL = """() => { const s = v => String(v ?? '').trim();
  return { luc: LIVE_T, live: LIVE_OK, cats: CATS,
    can: U.map(u => { const d = u.d || {}, nt = d.nt || {};
      return [u.code, u.pk, s(d.loai || u.loai), s(u.khu || d.lo), u.s === 'chua' && d.raw ? s(d.raw) : ST[u.s][0], s(d.ngay), s(d.gc), ...CATS.map(c => s(nt[c]))]; }),
    danh_ba: CONTACTS.map(c => ({ pk: s(c.pk), nt: s(c.ten), ct: s(c.co), pv: s(c.pv), dm: s(c.cht), sdt: s(c.sdt), em: s(c.em) })),
    bao_hanh: Object.fromEntries(Object.entries(BH).map(([k, a]) => [k, a.map(e => [s(e.ng), s(e.mt), e.tt === 'DXL' ? 'Đã xử lý' : e.tt === 'CKT' ? 'Chờ kiểm tra' : 'Chưa xử lý', s(e.tinh), s(e.nt)])])) }; }"""


def rows(p):
    out = []
    for l in open(p, encoding="utf-8"):
        if l.strip().startswith("{"):
            d = json.loads(l)
            if "id" in d and "data" in d:
                out.append({"id": d["id"], "data": d["data"]})
    return out


def main():
    page_f, live_f, sua_f, out_f = sys.argv[1:5]
    data = {"live": rows(live_f), "sua": rows(sua_f)}
    if not data["live"]:
        sys.exit("LOI: bộ live rỗng, không xuất")
    tmp = tempfile.mkdtemp()
    subprocess.run(["npm", "pack", XLSX, "--silent"], cwd=tmp, check=True, stdout=subprocess.DEVNULL)
    subprocess.run(["tar", "xzf", glob.glob(tmp + "/*.tgz")[0]], cwd=tmp, check=True)
    lib = open(tmp + "/package/dist/xlsx.full.min.js", encoding="utf-8").read()
    html = open(page_f, encoding="utf-8").read()

    def route(r):
        u = r.request.url
        if u == "https://mat-bang.local/":
            r.fulfill(body=html, content_type="text/html; charset=utf-8")
        elif "xlsx" in u:
            r.fulfill(body=lib, content_type="application/javascript", headers={"access-control-allow-origin": "*"})
        else:
            r.abort()

    with sync_playwright() as p:
        b = p.chromium.launch()
        g = b.new_page()
        g.route("**/*", route)
        g.add_init_script(STUB + "(" + json.dumps(data) + ")")
        g.goto("https://mat-bang.local/", wait_until="domcontentloaded")
        g.wait_for_function("() => window.__live && window.__sua", timeout=60000)
        g.wait_for_timeout(500)
        o = g.evaluate(PULL)
        b.close()
    if not o["live"] or len(o["can"]) < 3000 or not o["danh_ba"]:
        sys.exit("LOI: trang mặt bằng không nạp đủ dữ liệu, không xuất")
    vn = datetime.timezone(datetime.timedelta(hours=7))
    res = {"v": 1, "cap_nhat": datetime.datetime.now(vn).strftime("%Y-%m-%d %H:%M"),
           "so_lieu": datetime.datetime.fromtimestamp(o["luc"] / 1000, vn).strftime("%Y-%m-%d %H:%M"),
           "hang_muc": o["cats"], "can": sorted(o["can"], key=lambda r: (r[1], r[0])),
           "viet_tat": json.load(open(sys.argv[5], encoding="utf-8")) if len(sys.argv) > 5 else [],
           "danh_ba": o["danh_ba"], "bao_hanh": o["bao_hanh"]}
    json.dump(res, open(out_f, "w", encoding="utf-8"), ensure_ascii=False, separators=(",", ":"))
    n = len(o["cats"])
    for pk in sorted({r[1] for r in res["can"]}):
        a = [r for r in res["can"] if r[1] == pk]
        print(pk, len(a), "căn |", ", ".join(f"{c} {sum(bool(r[7 + i]) for r in a)}" for i, c in enumerate(o["cats"][:n])))
    print("Số liệu lúc", res["so_lieu"], "| danh bạ", len(res["danh_ba"]), "| căn có bảo hành", len(res["bao_hanh"]), "|", os.path.getsize(out_f), "byte")


main()
