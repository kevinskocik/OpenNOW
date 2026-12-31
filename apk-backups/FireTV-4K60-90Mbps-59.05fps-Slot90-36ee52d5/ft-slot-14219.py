import runpy,csv,statistics as st,glob,re,datetime
f=runpy.run_path('android/scripts/fire_tv_pipeline.py')
b='/tmp/ft-slot-14219.'
out='android/build/FireTV-Slot90-'
def save(k,rows):
 with open(out+k+'.csv','w') as h:
  w=csv.DictWriter(h,dict.fromkeys(k for x in rows for k in x));w.writeheader();w.writerows(rows)
def parse(l):return dict(re.findall(r'(\w+)=(\S+)',l))
log=open(b+'log').read().splitlines()
for file in sorted(glob.glob(b+'snap*')):
 y=open(file).read().splitlines()
 s=next(l for l in reversed(log) if l.startswith('sessionNs='))
 if s in y:log=log[:log.index(s)]+y[y.index(s):]
idx=[i for i,l in enumerate(log) if l.startswith('sessionNs=172418487877583')][1:122]
seg=[];net=[];ready={}
for block in open(b+'sf').read().split('SAMPLE ')[1:]:
 l=block.splitlines()
 if len(l)<10:continue
 s=f['read_presentations']('\n'.join(l[7:]))
 if not s:continue
 if not seg or not seg[-1]&s:seg.append(set())
 seg[-1].update(s)
 c=list(map(int,l[2].split()[1:9]))
 net.append([float(l[1].split()[0]),sum(c),c[3]+c[4],sum(map(int,l[3].split())),int(l[4].split()[1]),int(l[4].split()[4]),int(l[5].split()[5]),int(l[6].split()[-1]),int(l[5].split()[3])])
 for z in l[8:]:
  p=z.split()
  if len(p)==3 and all(q.isdigit() for q in p):
   req,act,rd=map(int,p)
   if 0<rd<=act:ready[act]=(act-rd)/1e6
while int(parse(log[idx[-1]])['timeNs'])>max(seg[-1]):idx.pop()
lines=[log[i] for i in idx]
r=list(f['rows'](lines,seg))
for x,l,old in zip(r,lines[1:],lines):
 for field in ['reclaimedSlots','releaseTraceOverflow']:x[field]=int(parse(l)[field])-int(parse(old)[field])
 x['latchAdvances']=int(parse(l)['latchAdvances'])-int(parse(old)['latchAdvances'])
 for k in ('audioAAudio','audioTrackActive','audioRetries','audioBufferFrames'):x[k]=int(parse(l)[k])
print('coverage',len(seg),len(r),max(x['seconds'] for x in r),sum(z['displayed']=='' for z in r))
save('Pipeline',r)
audio=[]
for block in open(b+'cpu').read().split('SAMPLE\n')[1:]:
 l=block.splitlines()
 for line in l:
  p=line.split()
  if len(p)==13 and p[1]=='10196' and p[0].startswith('0x'):
   audio.append(dict(s=float(l[0].split()[0]),track=p[0],active=p[3],write=int(p[-4]),read=int(p[-3]),xruns=int(p[-1])))
save('Audio',audio)
print('audio',len(audio),set((x['active'],x['track'],x['xruns']) for x in audio),set((x['audioAAudio'],x['audioRetries'],x['audioTrackActive']) for x in r))
prev=[x for x in csv.DictReader(open('android/build/FireTV-Selective90-Comparison.csv')) if x['build'] in ('SmoothInput90','Selective90')]
ts=sorted(set.union(*seg))
times=[int(parse(l)['timeNs']) for l in lines]
def measure(i,j):
 rows=r[i:j];t=lambda k:sum(float(z[k]) for z in rows)
 a,e=times[i],times[j]
 d=(e-a)/1e9
 g=[(y-x)/1e6 for x,y in zip(ts,ts[1:]) if a<y<=e]
 x,y=[min(net,key=lambda z:abs(z[0]-u/1e9)) for u in (a,e)]
 dt,c,idle,app,n,eth,udp,sock,err=[q-p for p,q in zip(x,y)]
 v=dict(build='Slot90',seconds=d)
 for k in f['STAGES']+['displayed']:v[k+'FPS']=t(k)/d
 keys=list(prev[0])
 for k in keys[keys.index('vsyncEarly'):keys.index('queueUs')]+['immediate','outputWithLaterInput','renderGaps','vsyncUnmatched']:v[k]=int(t(k))
 for k,jj in zip(['queueUs','codecUs','leadUs','assemblyUs'],['queued','output','submitted','assembled']):v[k]=t(k)/t(jj)
 v.update(ping=t('pingMs')/len(rows),pingMax=max(int(x['pingMs']) for x in rows),deficit=t('expected')-t('packets'),lateVsyncPct=100*t('vsyncLate')/max(1,t('vsyncMatched')),silenceMs=t('audioSilenceFrames')/48,discardedPCMms=t('audioDroppedBytes')/192)
 af=[x for x in audio if a/1e9-2.6<=x['s']<=e/1e9+2.6]
 v.update({'System CPU %':100*(1-idle/c),'OpenNOW CPU %':100*app/c,'Ethernet Mbps':n*8e-6/dt,'Longest display gap ms':max(g),'UDP receive buffer errors':udp,'Video socket drops':sock,'ethernetDrops':eth,'udpErrors':err,'Post submission loss %':100*(1-t('displayed')/t('submitted')),'Packet deficit %':100*v['deficit']/t('expected'),'AAudio XRun delta':af[-1]['xruns']-af[0]['xruns'],'audio backend':'MMAP' if all(z['active']=='yes' for z in af) else 'check','gapsOver42ms':sum(w>42 for w in g),'missed per min':60*(t('submitted')-t('displayed'))/d})
 for k in ['audioFeedGaps','sharedSlots','arrivalGaps','outputGaps']:v[k+' per min']=t(k)*60/d
 records=log[idx[i]+1:idx[j]+1]
 for prefix,k,wt,label in [('events=','dispatchUs','events','Android dispatch ms'),('nvst-input: events','event_to_channel_avg_us','events','Event to NVST ms'),('nvst-input: events','first_event_to_next_dtls_avg_us','batches','Next DTLS write proxy ms'),('nvst-input: packets','avg_queue_us','packets','Native queue ms')]:
  z=[parse(l) for l in records if l.startswith(prefix)]
  n=sum(int(x[wt]) for x in z)
  if not n:continue
  v[label]=sum(int(x[k])*int(x[wt]) for x in z)/n/1000
  if k=='event_to_channel_avg_us':v['Event to NVST max ms']=max(int(x['event_to_channel_max_us']) for x in z)/1000;v['NVST events']=n
 u=[val for stamp,val in ready.items() if a<stamp<=e]
 v.update(readyCount=len(u),readyToDisplayMs=st.mean(u),readyP95Ms=st.quantiles(u,n=100)[94])
 for field in ['reclaimedSlots','releaseTraceOverflow']:v[field]=int(t(field))
 v['latchAdvances']=int(t('latchAdvances'))
 return {k:round(x,5) if type(x)==float else x for k,x in v.items()}
v=measure(0,len(r));print(v)
save('Comparison',prev+[v])

a,e=times[0],times[-1]
g=[(y,(y-x)/1e6) for x,y in zip(ts,ts[1:]) if a<y<=e]
assert len(g)==v['displayed']==v['readyCount']
h=[w for _,w in g]
qs=st.quantiles(h,n=100,method='inclusive')
cad=[x for x in csv.DictReader(open('android/build/FireTV-Selective90-Cadence.csv')) if x['build'] in ('SmoothInput90','Selective90')]
cad.append(dict(build=v['build'],frames=len(g),medianMs=round(st.median(h),3),p95Ms=round(qs[94],3),p99Ms=round(qs[98],3),gapsOver25Ms=sum(x>25 for x in h),gapsOver42Ms=sum(x>42 for x in h),maxMs=round(max(h),3)))
save('Cadence',cad)
slow=[(t,w) for t,w in g if w>25]
save('Gaps',[dict(second=round((t-a)/1e9,4),gapMs=round(w,4)) for t,w in slow])
print('clusters',[(d,max((sum(0<=u-t<d*1e9 for u,_ in slow),round((t-a)/1e9,3)) for t,w in slow)) for d in (.25,1,5)])
print('regular',sum(31<w<36 for t,w in slow),'longest',sorted([(round(w,3),round((t-a)/1e9,2)) for t,w in slow],reverse=True)[:6])
print('first/end',[(k,parse(lines[0])[k],parse(lines[-1])[k]) for k in ['starts','queueRestarts','bufferRestarts','audioUnderrunEvents','audioSilenceFrames','audioDroppedBytes']])
media={l.split()[0]:parse(l) for l in open(b+'media') if 'media codec=' in l and a*1e-9<=datetime.datetime.fromisoformat(l.split()[0].replace('Z','+00:00')).timestamp()-1798581151.315<=e*1e-9}
save('MediaSamples',[dict(time=t,**x) for t,x in media.items()])
print('media',len(media),set((x['res'],x['codec']) for x in media.values()),st.mean(int(x['bitrateKbps']) for x in media.values())/1000)
if len(r)==120:
 windows=[dict(startInterval=i,**measure(i,i+30)) for i in (0,30,60,90)]
 save('Windows',windows)
 for x in windows: print('window',*[x[k] for k in ['displayedFPS','queueUs','codecUs','leadUs','lateVsyncPct','sharedSlots','latchAdvances','deficit','pingMax','System CPU %','Event to NVST ms']])
 for name in ['SmoothInput90','Selective90','Slot90']:
  z=list(csv.DictReader(open('android/build/FireTV-'+name+'-Gaps.csv')))
  s=[float(x['second']) for x in z]
  print(name,len(s),sum(t-u<0.25 for u,t in zip(s,s[1:])),max((sum(0<=u-t<1 for u in s),t) for t in s))
if len(r)==120:
 for i in (0,60):
  half=measure(i,i+60)
  print('half',i,*[half.get(k) for k in ['displayedFPS','System CPU %','OpenNOW CPU %','sharedSlots','gapsOver42ms','lateVsyncPct','firstPacketGaps','outputGaps','codecUs','Android dispatch ms','Event to NVST ms','Event to NVST max ms','audioShortWrites','silenceMs','deficit']])
  print('gaps',sum(times[i]<t<=times[i+60] for t,w in slow))
 print('dispatch',max(int(parse(l)['dispatchMaxMs']) for l in log[idx[0]+1:idx[-1]+1] if l.startswith('events=')))
 print('profile',set(l for l in open(b+'media') if l.startswith('Profile:')))

print('deficits',[(k,int(parse(lines[k])['expected'])-int(parse(lines[k])['packets'])) for k in (0,-1)])
print('adjusted intervals',sum(x['latchAdvances']>0 for x in r))
if len(r)==120:
 halves=[dict(startInterval=i,**measure(i,i+60)) for i in (0,60)]
 save('Minutes',halves)
 for i in (0,60):
  h=halves[i//60]
  print('late',i,h['vsyncLate'],h['vsyncMatched'],h['latchAdvances'],h['audioFeedGaps'])
 for stamp,gap in slow:
  if gap>42:
   j=next(j for j,t in enumerate(times[1:]) if t>=stamp)
   print('long',j,gap,*[r[j][k] for k in ['firstPacketGaps','outputGaps','vsyncLate','sharedSlots','latchAdvances','maxCodecUs']])
from collections import Counter
join=runpy.run_path('android/scripts/fire_tv_releases.py')['correlate']
cols='sessionNs targetNs expectedVsyncNs schedulingStartNs releaseEndNs status actualNs readyNs errorMs'.split()
allframes=list(join(log,open(b+'sf')))
fr=[q for q in allframes if a<q[3]<=e]
save('Releases',[dict(zip(cols,q)) for q in fr])
print('trace',len(fr),Counter(z[5] for z in fr), 'late/early actual',Counter(round(z[8]/16.68335) for z in fr if z[5]=='matched'))
print('release duration',st.mean((q[4]-q[3])/1e6 for q in fr))
shared=set()
for k in range(1,len(allframes)):
 if abs(allframes[k][2]-allframes[k-1][2])<8300000:
  shared.update((k-1,k))
print('shared',Counter(z[5] for k,z in enumerate(allframes) if k in shared and a<z[3]<=e))
byact={q[6]:i for i,q in enumerate(allframes) if q[5]=='matched'}
reasons=Counter()
for k in range(1,len(ts)):
 u,w=ts[k-1:k+1]
 if not a<w<=e or w-u<25000000:continue
 if u not in byact or w not in byact:reasons['unknown']+=1;continue
 m,n=byact[u],byact[w]
 if n==m+1:
  reasons['skipped target' if allframes[n][2]-allframes[m][2]>25000000 else 'adjacent']+=1
 elif n>m:
  reasons['intervening shared' if any(j in shared for j in range(m+1,n)) else 'intervening other']+=1
 else:reasons['reordered']+=1
print('gap reasons',reasons)
for label,items in [('unmatched', [z for z in fr if z[5]=='unmatched']),('matched',[z for z in fr if z[5]=='matched'])]:
 if items:print(label,'median lead, duration, fraction below one period',st.median((z[1]-z[3])/1e6 for z in items),st.median((z[4]-z[3])/1e6 for z in items),sum(z[1]-z[3]<16683350 for z in items),len(items))
for stamp,gap in slow:
 if gap>42:
  print('long gap release details',[(round((z[2]-stamp)/1e6,1),round((z[1]-z[3])/1e6,2),z[5],round(z[8],2) if z[8]!='' else '-') for z in fr if -70e6<z[2]-stamp<20e6])
print('missing after late',sum(allframes[k-1][5]=='matched' and allframes[k-1][8]>8.34 for k,z in enumerate(allframes) if k>0 and a<z[3]<=e and z[5]=='unmatched'))
