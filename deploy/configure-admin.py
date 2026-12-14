from pathlib import Path
import secrets,os
p=Path("/opt/jobb-shortlink/.env")
lines=p.read_text().splitlines()
remove=("GITHUB_","GOOGLE_","GEOIP_DB=","IP_HASH_SECRET=","ADMIN_INITIAL_")
lines=[x for x in lines if not x.startswith(remove)]
password=secrets.token_urlsafe(24)
lines+=["ADMIN_INITIAL_USERNAME=admin","ADMIN_INITIAL_PASSWORD="+password]
p.write_text("\n".join(lines)+"\n");os.chmod(p,0o600)
f=Path("/opt/jobb-shortlink/admin-login.txt")
f.write_text("URL https://jobb.lol\nUsername admin\nPassword "+password+"\n");os.chmod(f,0o600)
