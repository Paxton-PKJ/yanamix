from pathlib import Path
import ctypes,json,os,subprocess,sys,time,uuid
from ctypes import wintypes
exe,pid,target=sys.argv[1:];pid=int(pid);out=Path(target);out.mkdir(parents=True,exist_ok=False)
kernel=ctypes.WinDLL('kernel32',use_last_error=True)
kernel.OpenProcess.argtypes=[wintypes.DWORD,wintypes.BOOL,wintypes.DWORD];kernel.OpenProcess.restype=wintypes.HANDLE
kernel.WaitForSingleObject.argtypes=[wintypes.HANDLE,wintypes.DWORD];kernel.WaitForSingleObject.restype=wintypes.DWORD
kernel.CloseHandle.argtypes=[wintypes.HANDLE];kernel.CloseHandle.restype=wintypes.BOOL
kernel.QueryPerformanceCounter.argtypes=[ctypes.POINTER(ctypes.c_longlong)];kernel.QueryPerformanceCounter.restype=wintypes.BOOL
kernel.QueryPerformanceFrequency.argtypes=[ctypes.POINTER(ctypes.c_longlong)];kernel.QueryPerformanceFrequency.restype=wintypes.BOOL
def qpc():
 n=ctypes.c_longlong();assert kernel.QueryPerformanceCounter(ctypes.byref(n));return n.value
def save(name,v):(out/name).write_text(json.dumps(v,indent=2)+'\n')
handle=kernel.OpenProcess(0x100000|0x1000,False,pid);assert handle,ctypes.get_last_error()
session='Yanamix-atlas-product-'+str(pid)+'-'+uuid.uuid4().hex
cmd=[exe,'--process_id',str(pid),'--session_name',session,'--output_file',str(out/'presentmon.csv'),'--qpc_time','--v2_metrics','--write_display_metadata','--terminate_on_proc_exit','--no_console_stats','--no_track_gpu']
receipt=dict(command=cmd,target_pid=pid,helper_pid=os.getpid(),session=session,launch_qpc=qpc(),gpu_queue_metrics_enabled=False)
process=None;error=None
try:
 with (out/'presentmon.log').open('xb')as log:
  process=subprocess.Popen(cmd,stdout=log,stderr=subprocess.STDOUT,creationflags=subprocess.CREATE_NO_WINDOW);receipt['presentmon_pid']=process.pid
  while True:
   state=kernel.WaitForSingleObject(handle,0)
   if state==0:receipt['stop_reason']='target_process_exit';break
   assert state==258,('WaitForSingleObject',state,ctypes.get_last_error())
   if process.poll()is not None:raise RuntimeError('PresentMon exited before requested stop: '+str(process.returncode))
   if (out/'stop').exists():receipt['stop_reason']='test_cleanup';break
   if not(out/'ready.json').exists():
    status=subprocess.run(['logman.exe','query',session,'-ets'],capture_output=True,creationflags=subprocess.CREATE_NO_WINDOW)
    if status.returncode==0:
     (out/'session-ready.log').write_bytes(status.stdout+status.stderr);save('ready.json',dict(qpc=qpc(),target_pid=pid,session=session))
   time.sleep(.1) # Existing capture-wrapper polling resolution; no operation timeout.
except BaseException as t:error=t;receipt['error']=repr(t)
finally:
 if process is not None:
  if process.poll()is None:
   stop=[exe,'--session_name',session,'--terminate_existing_session'];receipt['stop_command']=stop;receipt['stop_begin_qpc']=qpc()
   r=subprocess.run(stop,capture_output=True,creationflags=subprocess.CREATE_NO_WINDOW);(out/'stop.log').write_bytes(r.stdout+r.stderr);receipt['stop_exit_code']=r.returncode
   if r.returncode and process.poll()is None:raise RuntimeError('Could not stop this unique PresentMon session')
  receipt['presentmon_exit_code']=process.wait();receipt['flushed_qpc']=qpc()
 assert kernel.CloseHandle(handle);save('receipt.json',receipt)
if error is not None:raise error
assert receipt['presentmon_exit_code']==0
