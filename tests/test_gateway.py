import os, pathlib, subprocess, tempfile, time, unittest, urllib.request, urllib.error, json, socket
ROOT=pathlib.Path(__file__).resolve().parents[1]
class GatewayTests(unittest.TestCase):
 @classmethod
 def setUpClass(cls):
  cls.tmp=tempfile.TemporaryDirectory(); subprocess.run(['javac','--release','17','-d',cls.tmp.name,*map(str,(ROOT/'src').glob('*.java'))],check=True)
  with socket.socket() as s:s.bind(('127.0.0.1',0));port=s.getsockname()[1]
  cls.url=f'http://127.0.0.1:{port}';cls.key='test-only-gateway-key';cls.proc=subprocess.Popen(['java','-cp',cls.tmp.name,'Gateway'],cwd=ROOT,env={**os.environ,'GATEWAY_KEY':cls.key,'MOCK_MODE':'true','BIND_HOST':'127.0.0.1','PORT':str(port)},stdout=subprocess.DEVNULL)
  for _ in range(80):
   try:urllib.request.urlopen(cls.url+'/health',timeout=.2).close();break
   except OSError:time.sleep(.1)
  else:raise RuntimeError('Server did not start')
 @classmethod
 def tearDownClass(cls):cls.proc.terminate();cls.proc.wait(timeout=5);cls.tmp.cleanup()
 def request(self,path,body=None,auth=True):
  headers={'Content-Type':'application/json'}
  if auth:headers['Authorization']='Bearer '+self.key
  req=urllib.request.Request(self.url+path,data=json.dumps(body).encode() if body is not None else None,headers=headers)
  try:r=urllib.request.urlopen(req,timeout=5)
  except urllib.error.HTTPError as e:r=e
  with r:return r.status,json.load(r)
 def chat(self,model='mock/primary',**kwargs):return self.request('/v1/chat/completions',{'model':model,'messages':[{'role':'user','content':'Hello'}],**kwargs})
 def test_health(self):self.assertEqual(self.request('/health',auth=False),(200,{'status':'up','mock':True}))
 def test_auth(self):self.assertEqual(self.request('/v1/models',auth=False)[0],401)
 def test_models(self):self.assertEqual(len(self.request('/v1/models')[1]['data']),3)
 def test_chat(self):code,r=self.chat();self.assertEqual(code,200);self.assertIn('Hello',r['choices'][0]['message']['content']);self.assertTrue(r['gateway']['mock'])
 def test_compare_mock_success(self):
  code, result = self.request('/api/compare', dict(provider='gemini', model='gemini-2.5-flash', prompt='Same prompt'), auth=False)
  self.assertEqual(code, 200)
  self.assertEqual(result['model'], 'gemini-2.5-flash')
  self.assertIn('Same prompt', result['text'])
  self.assertTrue(result['mock'])
 def test_compare_mock_failure(self):
  code, result = self.request('/api/compare', dict(provider='anthropic', model='failing', prompt='Same prompt'), auth=False)
  self.assertEqual(code, 502)
  self.assertEqual(result['error']['provider_status'], 503)
 def test_compare_disallows_custom_destinations(self):
  code, _ = self.request('/api/compare', dict(provider='openai', model='gpt-4o-mini', prompt='Same prompt', endpoint='https://example.com'), auth=False)
  self.assertEqual(code, 400)
 def test_fallback(self):code,r=self.chat('mock/failing',fallback_models=['mock/backup']);self.assertEqual(code,200);self.assertEqual(r['model'],'mock/backup');self.assertEqual(r['gateway']['attempts'],2)
 def test_all_fail(self):self.assertEqual(self.chat('mock/failing')[0],503)
 def test_unknown(self):self.assertEqual(self.chat('unknown')[0],400)
 def test_stream_rejected(self):self.assertEqual(self.chat(stream=True)[0],400)
 def test_token_limit(self):self.assertEqual(self.chat(max_tokens=99999)[0],400)
 def test_metrics(self):self.assertEqual(self.request('/metrics')[0],200)
 def test_ui(self):
  with urllib.request.urlopen(self.url+'/') as r:self.assertIn(b'Model playground',r.read())
 def test_invalid_message(self):self.assertEqual(self.request('/v1/chat/completions',{'model':'mock/primary','messages':[{'role':'tool','content':'x'}]})[0],400)
 def test_z_rate_limit(self):
  codes=[self.chat()[0] for _ in range(65)];self.assertIn(429,codes)
if __name__=='__main__':unittest.main(verbosity=2)
