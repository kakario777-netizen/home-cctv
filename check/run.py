"""가상 폰에서 앱을 눌러 보며 화면을 찍는다. 결과는 out/ 에."""
import subprocess, time, re, os, sys
P='com.kakario.homecctv'; os.makedirs('out',exist_ok=True); log=open('out/log.txt','w')
def sh(c,t=60):
    try: return subprocess.run(['adb']+c,capture_output=True,timeout=t).stdout
    except subprocess.TimeoutExpired: return b''
def say(*a): print(*a); print(*a,file=log,flush=True)
api=int(sh(['shell','getprop','ro.build.version.sdk']).strip() or 0); n=0
def shot(name):
    global n; n+=1
    sh(['shell','screencap','-p','/sdcard/s.png']); sh(['pull','/sdcard/s.png',f'out/{n:02d}_{name}.png'])
def dump():
    sh(['shell','uiautomator','dump','/sdcard/u.xml']); return sh(['shell','cat','/sdcard/u.xml']).decode('utf8','ignore')
def tap(label,idx=0):
    for _ in range(3):
        x=dump(); m=[re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',t) for t in re.findall(r'<node[^>]*>',x) if f'"{label}"' in t]
        m=[k for k in m if k]
        if len(m)>idx:
            a,b,c,d=map(int,m[idx].groups()); sh(['shell','input','tap',str((a+c)//2),str((b+d)//2)]); say('tap',label); return True
        time.sleep(2)
    say('MISSING',label); return False
def alive():
    crash=sh(['logcat','-d','-b','crash']).decode('utf8','ignore') if api>=21 else ''
    crash+='\n'.join(l for l in sh(['logcat','-d','AndroidRuntime:E','libc:F','DEBUG:*','*:S']).decode('utf8','ignore').splitlines())
    return P not in crash and 'FATAL' not in crash, crash
sh(['logcat','-c'])
say('storage',sh(['shell','ls -l /sdcard; mount | grep -i sdcard'])[-300:])
say('install',sh(['install','-r','-g','app-debug.apk'] if api>=23 else ['install','-r','app-debug.apk'],300)[-200:])
def start(*x): say(sh(['shell','am','start','-f','0x10008000','-n',f'{P}/.DemoActivity',*x])[-200:])
sh(['shell','am','start','-n',f'{P}/.MainActivity']); time.sleep(8); shot('login')
sh(['shell','am','force-stop',P])
NA=[]
if api<21:
    sh(['root']); time.sleep(3)
    for _ in range(6):
        c=sh(['shell','dumpsys','media.camera']).decode('utf8','ignore'); k=re.search(r'Number of camera devices: (\d+)',c)
        say('cameras',k and k[1])
        if k and int(k[1])>0: break
        sh(['shell','stop','media']); time.sleep(2); sh(['shell','start','media']); time.sleep(12)
    start(); time.sleep(20); tap('보기'); time.sleep(12); shot('audio_try')
    d=[l for l in sh(['logcat','-d']).decode('utf8','ignore').splitlines() if 'DEBUG' in l or 'libc' in l or ' rtc' in l or 'E/rtc' in l]
    say('AUDIO RUN','\n'.join(d[:60])); tap('OK'); NA=['--ez','noaudio','true']
    sh(['shell','am','force-stop',P]); sh(['logcat','-c']); sh(['shell','pm','clear',P])
start(*NA); time.sleep(20); shot('list')
tap('보기'); time.sleep(12); shot('view')
tap('조작'); time.sleep(1); shot('tools')
tap('플래시'); time.sleep(2); tap('전환'); time.sleep(5); shot('flip')
tap('화질'); time.sleep(4); tap('야간'); time.sleep(2); tap('회전'); time.sleep(2); shot('rotate')
tap('회전'); tap('회전'); tap('회전')
tap('사진'); time.sleep(3)
tap('녹화'); time.sleep(8); shot('rec'); tap('녹화'); time.sleep(4)
tap('말하기'); time.sleep(1); tap('소리'); time.sleep(1); shot('talk')
tap('뒤로'); time.sleep(4); shot('list2')
tap('메뉴'); time.sleep(2); shot('menu'); sh(['shell','input','keyevent','4']); time.sleep(1)
start('--ei','motion','3',*NA); time.sleep(35); shot('motion')
tap('움직임 기록'); time.sleep(5); shot('events'); tap('뒤로'); time.sleep(2)
tap('설정'); time.sleep(3); shot('settings'); tap('움직임 알림'); time.sleep(3); tap('뒤로'); time.sleep(2)
tap('이 폰을 카메라로 쓰기'); time.sleep(3); shot('camera'); time.sleep(2); tap('카메라 끄기'); time.sleep(4); shot('camera_off')
say(sh(['shell','ls -lR /sdcard/Pictures/HomeCCTV /sdcard/Movies/HomeCCTV']).decode())
v=re.findall(r'CCTV_\S+\.mp4',sh(['shell','ls /sdcard/Movies/HomeCCTV']).decode())
if v: sh(['pull','/sdcard/Movies/HomeCCTV/'+v[-1],'out/rec.mp4'])
ok,crash=alive(); say('CRASH FREE' if ok else 'CRASH\n'+crash[-6000:])
say('\n'.join(l for l in sh(['logcat','-d','-v','time','cctv:V','*:S']).decode('utf8','ignore').splitlines()[:60]))
open('out/logcat.txt','wb').write(b'\n'.join(sh(['logcat','-d','-v','time']).splitlines()[-1500:]))
