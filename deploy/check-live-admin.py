import urllib.request,urllib.error,http.cookiejar,json
from pathlib import Path
credentials=dict(line.split(" ",1) for line in Path("/opt/jobb-shortlink/admin-login.txt").read_text().splitlines())
jar=http.cookiejar.CookieJar()
client=urllib.request.build_opener(urllib.request.HTTPCookieProcessor(jar))
base="https://jobb.lol"
def request(path,data=None,token=None):
 headers={"Content-Type":"application/json"}
 if token: headers[token["headerName"]]=token["token"]
 req=urllib.request.Request(base+path,data=json.dumps(data).encode() if data is not None else None,headers=headers)
 try: response=client.open(req,timeout=15)
 except urllib.error.HTTPError as error:
  print(error.read().decode()); raise
 with response:
  raw=response.read()
  return json.loads(raw).get("data") if raw else None
csrf=request("/api/auth/csrf")
request("/api/auth/login",{"username":credentials["Username"],"password":credentials["Password"]},csrf)
me=request("/api/auth/me")
groups=request("/api/groups")
assert me["nickname"]=="管理员" and len(groups)==1
scope="?scopeType=GROUP&scopeId="+groups[0]["id"]
report=request("/api/analytics/report"+scope)
assert "uip" not in report["overview"] and "ipRanking" not in report
request("/api/analytics/logs"+scope)
request("/api/auth/logout",{},csrf)
try: request("/api/auth/me")
except urllib.error.HTTPError as e: assert e.code==401
else: raise RuntimeError("Logout did not invalidate session")
print("Live deployment checks passed: login, account, default group, report, logs, logout.")

