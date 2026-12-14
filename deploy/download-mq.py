import concurrent.futures,urllib.request,pathlib
url='https://archive.apache.org/dist/rocketmq/5.3.2/rocketmq-all-5.3.2-bin-release.zip'
size=90960302; chunk=4*1024*1024; root=pathlib.Path('/tmp/mq-parts');root.mkdir(exist_ok=True)
def get(i):
 start=i*chunk;end=min(size-1,start+chunk-1);p=root/str(i)
 if p.exists() and p.stat().st_size==end-start+1:return
 for retry in range(4):
  try:
   req=urllib.request.Request(url,headers={'Range':f'bytes={start}-{end}'})
   with urllib.request.urlopen(req,timeout=120) as r:
    data=r.read()
   if len(data)!=end-start+1:raise RuntimeError('range size mismatch')
   p.write_bytes(data);return
  except Exception:
   if retry==3:raise
with concurrent.futures.ThreadPoolExecutor(max_workers=12) as pool:list(pool.map(get,range((size+chunk-1)//chunk)))
with open('/tmp/rocketmq-fast.zip','wb') as out:
 for i in range((size+chunk-1)//chunk):out.write((root/str(i)).read_bytes())
print('RocketMQ archive complete')
