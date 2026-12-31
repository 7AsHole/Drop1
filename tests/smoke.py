"""Run from project root after cargo build --release on Windows."""
import http.client
import io
import zipfile
import ctypes
import sys
import os
import json
from pathlib import Path
import re
import socket
import subprocess
import tempfile
import time


def memory(label):
    count = subprocess.check_output([
        "powershell.exe", "-NoProfile", "-Command",
        f"(Get-Process -Id {server.pid}).WorkingSet64"
    ])
    private = subprocess.check_output([
        "powershell.exe", "-NoProfile", "-Command",
        f"(Get-CimInstance Win32_PerfFormattedData_PerfProc_Process -Filter 'IDProcess={server.pid}').WorkingSetPrivate"
    ])
    print(label, int(count), "total bytes",private.strip(),"private bytes")


def request(method, path, body=None, name="pic.jpg", pin=None, size=1, extra=None):
    conn = http.client.HTTPConnection("127.0.0.1", 8787, timeout=10)
    conn.request(method, path, body, {"X-Drop-Name": name, "X-Drop-Code": pin or code, "X-Drop-Size":str(size), **(extra or {})})
    response = conn.getresponse()
    data = response.read()
    conn.close()
    return response.status, data


sample = f"drop-test-{os.getpid()}.jpg"


def decide(size, accept=True, more="[]", tree=None, copy=False):
    status, data = request("POST", "/offer", body=json.dumps(tree).encode() if tree else None, name=sample, size=size, extra={"X-Tree":"16"} if tree else {"X-Batch":more})
    assert status == 201, (status, data)
    key = data.decode()
    path = "/upload/" + key
    poll = "/offer/" + key
    assert request("GET", poll)[1] == b"pending"
    assert request("PUT", path, b"x")[1] == b"pending"
    assert request("POST", "/offer")[0] == 409
    ui = ctypes.windll.user32
    buf = ctypes.create_unicode_buffer(1024)
    for _ in range(100):
        hwnd = ui.FindWindowW("Drop1Request", "Drop - Incoming file")
        if hwnd:
            ui.GetDlgItemTextW(hwnd, 65535, buf, len(buf))
            if sample in buf.value and ui.IsWindowVisible(hwnd):
                break
        time.sleep(.05)
    else:
        raise AssertionError(f"Missing test dialog: {buf.value!r}")
    ui.GetDlgItemTextW(hwnd, 3, buf, len(buf))
    assert buf.value == "Save as\u2026", buf.value
    ui.GetDlgItemTextW(hwnd, 4, buf, len(buf))
    assert buf.value == "Copy"
    button = 4 if copy else 1 if accept else 2
    ui.GetDlgItemTextW(hwnd, button, buf, len(buf))
    assert buf.value == ("Copy" if copy else "Save" if accept else "Cancel"), buf.value
    ui.PostMessageW(hwnd, 0x111, button, ui.GetDlgItem(hwnd, button))
    for _ in range(50):
        state = request("GET", poll)[1]
        if state != b"pending":
            break
        time.sleep(.05)
    assert state == (b"accepted" if accept else b"rejected"), state
    return (path,hwnd) if copy else path


with tempfile.TemporaryDirectory(dir="target") as home:
    folder = Path(home) / "Downloads" / "Drop"
    server = subprocess.Popen(
        [sys.argv[1] if len(sys.argv)>1 else "target/release/drop1.exe", "127.0.0.1"], stdout=subprocess.PIPE,
        env=dict(os.environ, USERPROFILE=os.path.abspath(home)), text=True
    )
    try:
        output = "".join(server.stdout.readline() for _ in range(5))
        code = re.search(r"Code: (\d{8})", output)[1]
        admin = server.stdout.readline().strip().split("#")[-1]
        time.sleep(2)
        memory("Idle")
        assert b"Send to laptop" in request("GET", "/")[1]
        assert request("PUT", "/upload", b"a", pin="wrong")[0] == 403
        result, token = request("POST", "/pair", pin=code)
        assert result == 201 and len(token)==32
        assert request("POST", "/pair", pin=code)[0]==403
        assert request("GET", "/inbox", pin=token.decode())==(200,b"[]")
        assert request("GET", "/inbox", pin=code)[0]==403
        key=token.decode()
        def session(ip):
            return subprocess.check_output([os.environ["DROP_JAVA"],"-cp","target/v16/peer-test","local.dropone.LaptopTest",ip],input=key+"\n",text=True).strip()
        code=session("127.0.0.1") if "DROP_JAVA" in os.environ else key
        assert request("GET","/ping",pin=code)==(200,b"ok")
        for name in ["..%2Fpic.jpg", "NUL.txt", "bad%3Aname", "C%3A%5Cfile"]:
            assert request("POST", "/offer", name=name)[0] == 400
        assert request("PUT", "/upload", b"a")[0] == 404
        cancelled = decide(1, False)
        assert request("PUT", cancelled, b"x")[1] == b"rejected"
        assert not list(folder.iterdir())
        if os.environ.get("DROP_CLIP_TEST"):
            import win32clipboard as clip
            ui = ctypes.windll.user32
            for final in (2,1):
                path, hwnd = decide(4,copy=True)
                assert request("PUT",path,b"clip")[0]==201
                buf = ctypes.create_unicode_buffer(512)
                for _ in range(100):
                    ui.GetDlgItemTextW(hwnd,11,buf,len(buf))
                    if buf.value.startswith("Copied."):break
                    time.sleep(.05)
                assert buf.value.startswith("Copied."),buf.value
                assert ui.IsWindowVisible(hwnd) and not (folder/sample).exists()
                clip.OpenClipboard()
                try:
                    copied,=clip.GetClipboardData(15)
                    assert Path(copied).read_bytes()==b"clip"
                finally:clip.CloseClipboard()
                ui.PostMessageW(hwnd,0x111,final,ui.GetDlgItem(hwnd,final))
                for _ in range(60):
                    if not ui.IsWindow(hwnd):break
                    time.sleep(.05)
                assert not ui.IsWindow(hwnd)
                assert Path(copied).read_bytes()==b"clip"
                if final==1:
                    assert (folder/sample).read_bytes()==b"clip"
                    (folder/sample).unlink()
                else:assert not (folder/sample).exists()
            print("PASS: Copy keeps dialog open, then Cancel or Save")
        path = decide(20)
        assert request("PUT", path, b"x")[1] == b"size mismatch"
        with socket.create_connection(("127.0.0.1", 8787)) as sock:
            sock.sendall((f"PUT {path} HTTP/1.1\r\nX-Drop-Code: {code}\r\n"
                          "X-Drop-Name: pic.jpg\r\nContent-Length: 20\r\n\r\nabc").encode())
            sock.shutdown(socket.SHUT_WR)
            with sock.makefile("rb") as response:
                assert response.readline().startswith(b"HTTP/1.1 500 ")
        assert not list(folder.iterdir())
        body = os.urandom(16 * 1024**2)
        path = decide(len(body))
        assert request("PUT", path, body) == (201, sample.encode())
        assert request("PUT", path, b"x")[1] == b"expired"
        duplicate = sample.replace(".jpg"," (1).jpg")
        assert request("PUT", decide(4), b"copy") == (201, duplicate.encode())
        assert (folder / sample).read_bytes() == body
        assert (folder / duplicate).read_bytes() == b"copy"
        batch=decide(1,more='[["second.jpg",2]]')
        assert request("PUT",batch,b"a")[0]==201
        assert request("PUT",batch,b"bc")[0]==201
        assert (folder/"second.jpg").read_bytes()==b"bc"
        time.sleep(3)
        memory("Idle after 16 MiB transfer")
        assert request("POST","/offer",b'[["../file",1]]',extra={"X-Tree":"16"})[0]==400
        tree=[[sample,1],["Trip/",0],["Trip/empty/",0],["Trip/photo one.jpg",5],["Other/",0],["Other/sub/",0],["Other/sub/two.txt",5],["empty.txt",0]]
        assert request("PUT",decide(11,tree=tree),b"xalphabravo")[0]==201
        assert (folder/"Trip"/"empty").is_dir() and (folder/"Other"/"sub"/"two.txt").read_bytes()==b"bravo"
        assert request("PUT",decide(0,tree=[[sample+"/",0]]),b"")[0]==201
        if os.environ.get("DROP_LARGE"):
            chunk=b"a"*(1024*1024)
            size=500*len(chunk)
            path=decide(size,tree=[[sample+"/",0],[sample+"/movie.bin",size]])
            conn=http.client.HTTPConnection("127.0.0.1",8787,timeout=60)
            conn.request("PUT",path,(chunk for _ in range(500)),{"X-Drop-Code":code,"Content-Length":str(size)})
            assert conn.getresponse().status==201
            conn.close()
            assert any(p.stat().st_size==size for p in folder.rglob("movie.bin"))
            memory("After 500 MiB transfer")
        assert request("POST","/admin/state",pin=key)[0]==403
        def dashboard(action="state",value=""):
            status,raw=request("POST","/admin/"+action,pin=admin,extra={"X-Value":value})
            assert status==200,raw
            return json.loads(raw)
        assert key in dashboard()["settings"]["devices"]
        app=Path(home)/"AppData"/"Local"/"Drop1"
        (app/"selection.json").write_text(json.dumps([str((folder/sample).absolute())]))
        outgoing=dashboard("send",key)["out"][0][0]
        assert request("GET","/get/"+outgoing,pin="invalid")[0]==403
        assert request("GET","/get/"+outgoing,pin=key)==(200,body)
        assert request("GET","/get/"+outgoing,pin=key)[0]==404
        if "DROP_JAVA" in os.environ:
            old=code
            server.terminate()
            server.wait()
            server=subprocess.Popen([sys.argv[1],"127.0.0.2"],stdout=subprocess.PIPE,env=dict(os.environ,USERPROFILE=os.path.abspath(home)),text=True)
            for _ in range(6):server.stdout.readline()
            moved=session("127.0.0.2")
            conn=http.client.HTTPConnection("127.0.0.2",8787,timeout=5)
            conn.request("GET","/ping",headers={"X-Drop-Code":moved})
            assert conn.getresponse().read()==b"ok"
            conn.close()
            server.terminate()
            server.wait()
            server=subprocess.Popen([sys.argv[1],"127.0.0.1"],stdout=subprocess.PIPE,env=dict(os.environ,USERPROFILE=os.path.abspath(home)),text=True)
            for _ in range(5):server.stdout.readline()
            admin=server.stdout.readline().strip().split("#")[-1]
            assert request("GET","/ping",pin=old)[0]==403
            code=session("127.0.0.1")
            assert request("GET","/ping",pin=code)==(200,b"ok")
            print("PASS: Android client verified laptop on two addresses without pairing again")
        assert key not in dashboard("remove",key)["settings"]["devices"]
        assert request("GET","/inbox",pin=key)[0]==403
        assert request("GET","/ping",pin=code)[0]==403
        def pair_device(install):
            pin=dashboard("renew")["pin"]
            status,raw=request("POST","/pair",pin=pin,extra={"X-Value":install,"X-Device":"I2219"})
            assert status==201
            return raw.decode()
        first=pair_device("a"*32)
        second=pair_device("b"*32)
        dashboard("prefer",first)
        new=pair_device("a"*32)
        settings=dashboard()["settings"]
        assert set(settings["devices"].values())=={"I2219","I2219 (2)"}
        assert dashboard("rename",second+":Work%20phone")["settings"]["devices"][second]=="Work phone"
        assert dashboard("computer","My%20laptop")["settings"]["computer"]=="My laptop"
        assert request("GET","/name",pin=second)==(200,b"My laptop")
        assert set(settings["devices"])=={new,second} and settings["preferred"]==new
        assert request("GET","/inbox",pin=first)[0]==403
        ui=ctypes.windll.user32
        hwnd=0
        while True:
            hwnd=ui.FindWindowExW(0,hwnd,"Drop1Tray","Drop1")
            assert hwnd
            pid=ctypes.c_ulong()
            ui.GetWindowThreadProcessId(hwnd,ctypes.byref(pid))
            if pid.value==server.pid:break
        (app/"send-456.json").write_text(json.dumps([str((folder/sample).absolute())]))
        ui.SendMessageW(hwnd,0x8002,456,0)
        assert request("GET","/inbox",pin=second)==(200,b"[]")
        queued=json.loads(request("GET","/inbox",pin=new)[1])
        assert len(queued)==1
        assert request("POST","/reject/"+queued[0]["id"],pin=new)[0]==200
        (app/"send-457.json").write_text(json.dumps({"paths":[str((folder/sample).absolute())],"route":settings["routes"][second]}))
        ui.SendMessageW(hwnd,0x8002,457,0)
        assert request("GET","/inbox",pin=new)==(200,b"[]")
        assert len(json.loads(request("GET","/inbox",pin=second)[1]))==1
        one=folder/"photo one.jpg"
        two=folder/"duplicates"/one.name
        two.parent.mkdir()
        empty=folder/"empty.txt"
        one.write_bytes(b"alpha")
        two.write_bytes(b"bravo")
        empty.touch()
        def multi(serial):
            paths=[str(p.absolute()) for p in (one,two,empty)]
            (app/f"send-{serial}.json").write_text(json.dumps({"paths":paths,"route":settings["routes"][new]}))
            ui.SendMessageW(hwnd,0x8002,serial,0)
            rows=json.loads(request("GET","/inbox",pin=new)[1])
            assert len(rows)==1 and rows[0]["file"]["count"]==3 and rows[0]["file"]["size"]==10,rows
            return rows[0]["id"]
        batch=multi(458)
        assert request("GET","/get/"+batch,pin=second)[0]==404
        assert request("POST","/reject/"+batch,pin=new)[0]==200
        assert request("GET","/get/"+batch,pin=new)[0]==404
        batch=multi(459)
        status,data=request("GET","/get/"+batch,pin=new)
        assert status==200
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            assert archive.namelist()==[one.name,"photo one (2).jpg",empty.name]
            assert [archive.read(n) for n in archive.namelist()]==[b"alpha",b"bravo",b""]
        def mixed(serial):
            paths=[str((folder/p).absolute()) for p in ("Trip","Other","empty.txt")]
            (app/f"send-{serial}.json").write_text(json.dumps({"paths":paths,"route":settings["routes"][new]}))
            ui.SendMessageW(hwnd,0x8002,serial,0)
            row=json.loads(request("GET","/inbox",pin=new)[1])[0]
            assert row["file"]["count"]==7 and row["file"]["folders"]==4
            return "/get/"+row["id"]
        status,stream=request("GET",mixed(461),pin=new,extra={"X-Value":"stream16"})
        assert status==200 and not stream.startswith(b"PK")
        if "DROP_JAVA" in os.environ:
            subprocess.run([os.environ["DROP_JAVA"],"-cp","target/v16/peer-test","local.dropone.BatchTest"],input=stream,check=True)
        status,data=request("GET",mixed(462),pin=new)
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            assert "Trip/empty/" in archive.namelist() and archive.read("Other/sub/two.txt")==b"bravo"
        assert request("GET","/get/"+batch,pin=new)[0]==404
        batch=multi(460)
        one.write_bytes(b"changed")
        assert request("GET","/get/"+batch,pin=new)[0]==409
        assert request("POST","/unpair",pin=new)[0]==200
        assert new not in dashboard()["settings"]["devices"]
        memory("Tray after both directions")
        print("Passed")
    finally:
        server.terminate()
        server.wait()
