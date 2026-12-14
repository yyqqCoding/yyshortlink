import os,json,secrets,subprocess,pathlib
base=pathlib.Path('/opt/jobb-shortlink')
env={}
p=base/'.env'
if p.exists():
 for line in p.read_text().splitlines():
  if '=' in line and not line.startswith('#'):
   k,v=line.split('=',1);env[k]=v
container='jobb-shortlink-mysql-1'
info=json.loads(subprocess.check_output(['docker','inspect',container]))[0]
old=dict(x.split('=',1) for x in info['Config']['Env'] if '=' in x)
root=old['MYSQL_ROOT_PASSWORD']
password=secrets.token_hex(24);newroot=secrets.token_hex(24)
sql="ALTER USER 'shortlink'@'%' IDENTIFIED BY '"+password+"'; ALTER USER 'root'@'%' IDENTIFIED BY '"+newroot+"'; ALTER USER 'root'@'localhost' IDENTIFIED BY '"+newroot+"'; FLUSH PRIVILEGES;"
r=subprocess.run(['docker','exec','-i','-e','MYSQL_PWD='+root,container,'mysql','-uroot'],input=sql.encode(),stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
if r.returncode: raise SystemExit('Credential rotation failed')
env.update(DB_PASSWORD=password,MYSQL_ROOT_PASSWORD=newroot,JWT_SECRET=secrets.token_hex(32),IP_HASH_SECRET=env.get('IP_HASH_SECRET') or secrets.token_hex(32),DB_USERNAME='shortlink',DB_URL='jdbc:mysql://127.0.0.1:3306/jobb_shortlink?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC',REDIS_HOST='127.0.0.1',REDIS_PORT='6379',MQ_ENDPOINT='127.0.0.1:8081',SHORTLINK_DOMAIN='https://jobb.lol',EXPORT_DIR='/var/lib/jobb-shortlink/exports')
p.write_text('\n'.join(k+'='+v for k,v in env.items())+'\n');os.chmod(p,0o600)
print('Database and signing credentials rotated. Secret values withheld.')
