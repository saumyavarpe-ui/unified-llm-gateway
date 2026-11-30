import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class Gateway {
 record Route(String alias,String provider,String model,String endpoint,String key){}
 record Reply(String text,Map<String,Object> usage){}
 static class Failure extends Exception{final int status;Failure(int status){this.status=status;}}
 static final Map<String,Route> routes=new LinkedHashMap<>();
 static final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
 static final AtomicLong requests=new AtomicLong(),success=new AtomicLong(),fallbacks=new AtomicLong(),failures=new AtomicLong();
 static final Semaphore slots=new Semaphore(8);
 static String secret;static boolean mock, playgroundOnly;static long window=0;static int count=0;
 static String env(String k,String def){return System.getenv().getOrDefault(k,def);}
 static void add(String alias,String provider,String model,String url,String key){routes.put(alias,new Route(alias,provider,model,url,key));}
 static synchronized boolean budget(){long n=System.nanoTime();if(n-window>=60_000_000_000L||window==0){window=n;count=0;}return count++<60;}
 static final String OPENAI_URL = "https://api.openai.com/v1/chat/completions";
 static final String ANTHROPIC_URL = "https://api.anthropic.com/v1/messages";
 static final String GEMINI_URL = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
 static void mainRoutes(){if(mock){add("mock/primary","mock","primary","","");add("mock/backup","mock","backup","","");add("mock/failing","mock","failing","","");return;}
  String k=env("OPENAI_API_KEY","");if(!k.isBlank())add("openai/chat","openai",env("OPENAI_MODEL","gpt-4o-mini"),OPENAI_URL,k);
  k=env("ANTHROPIC_API_KEY","");if(!k.isBlank()&&!env("ANTHROPIC_MODEL","").isBlank())add("anthropic/chat","anthropic",env("ANTHROPIC_MODEL",""),ANTHROPIC_URL,k);
  k=env("GEMINI_API_KEY","");if(!k.isBlank()&&!env("GEMINI_MODEL","").isBlank())add("gemini/chat","gemini",env("GEMINI_MODEL",""),GEMINI_URL,k);
  if(!env("OLLAMA_MODEL","").isBlank())add("ollama/chat","ollama",env("OLLAMA_MODEL",""),env("OLLAMA_URL","http://127.0.0.1:11434")+"/v1/chat/completions","");
  if(!env("COMPAT_MODEL","").isBlank()&&!env("COMPAT_BASE_URL","").isBlank())add("compatible/chat","compatible",env("COMPAT_MODEL",""),env("COMPAT_BASE_URL","").replaceAll("/+$","")+"/chat/completions",env("COMPAT_API_KEY",""));
 }
 static Reply call(Route r,List<Object> messages,int max) throws Failure{
  return call(r, messages, max, false);
 }
 static Reply call(Route r,List<Object> messages,int max,boolean comparison) throws Failure{
  if(r.provider.equals("mock")){if(r.model.equals("failing"))throw new Failure(503);return new Reply("Mock response from "+r.alias+": "+Json.obj(messages.get(messages.size()-1)).get("content"),Map.of("prompt_tokens",0,"completion_tokens",0,"total_tokens",0));}
  try{Map<String,Object> body=new LinkedHashMap<>();body.put("model",r.model);body.put(comparison && r.provider.equals("openai") ? "max_completion_tokens" : "max_tokens",max);HttpRequest.Builder req=HttpRequest.newBuilder(URI.create(r.endpoint)).timeout(Duration.ofSeconds(25)).header("Content-Type","application/json");
   if(r.provider.equals("anthropic")){List<Object> chat=new ArrayList<>();List<String> system=new ArrayList<>();for(Object o:messages){Map<String,Object> m=Json.obj(o);if(m.get("role").equals("system"))system.add(Json.str(m.get("content")));else chat.add(m);}body.put("messages",chat);if(!system.isEmpty())body.put("system",String.join("\n",system));req.header("x-api-key",r.key).header("anthropic-version","2023-06-01");}
   else{body.put("messages",messages);if(!r.key.isBlank())req.header("Authorization","Bearer "+r.key);}
   HttpResponse<String> res=client.send(req.POST(HttpRequest.BodyPublishers.ofString(Json.write(body))).build(),HttpResponse.BodyHandlers.ofString());if(res.statusCode()/100!=2)throw new Failure(res.statusCode());Map<String,Object> data=Json.obj(Json.parse(res.body()));String text;Map<String,Object> usage=data.get("usage") instanceof Map?Json.obj(data.get("usage")):Map.of();
   if(r.provider.equals("anthropic")){StringBuilder b=new StringBuilder();for(Object o:Json.arr(data.get("content"))){Map<String,Object> block=Json.obj(o);if("text".equals(block.get("type")))b.append(Json.str(block.get("text")));}text=b.toString();usage=anthropicUsage(usage);}
   else{text=Json.str(Json.obj(Json.obj(Json.arr(data.get("choices")).get(0)).get("message")).get("content"));usage=compatibleUsage(usage);}if(text.isBlank())throw new Failure(502);return new Reply(text,usage);
  }catch(Failure e){throw e;}catch(InterruptedException e){Thread.currentThread().interrupt();throw new Failure(503);}catch(Exception e){throw new Failure(502);}
 }
 static Map<String,Object> anthropicUsage(Map<String,Object> raw) {
  Map<String,Object> usage = new LinkedHashMap<>();
  copyTokenCount(raw, "cache_read_input_tokens", usage, "cached_input_tokens");
  copyTokenCount(raw, "cache_creation_input_tokens", usage, "cache_write_tokens");
  if (raw.get("input_tokens") instanceof Number input && raw.get("output_tokens") instanceof Number output) {
   long prompt = input.longValue() + tokenCount(usage, "cached_input_tokens") + tokenCount(usage, "cache_write_tokens");
   usage.put("prompt_tokens", prompt);
   usage.put("completion_tokens", output);
   usage.put("total_tokens", prompt + output.longValue());
  }
  return usage;
 }
 static Map<String,Object> compatibleUsage(Map<String,Object> raw) {
  Map<String,Object> usage = new LinkedHashMap<>(raw);
  if (raw.get("prompt_tokens_details") instanceof Map<?,?> details) {
   copyTokenCount(Json.obj(details), "cached_tokens", usage, "cached_input_tokens");
  }
  if (raw.get("completion_tokens_details") instanceof Map<?,?> details) {
   copyTokenCount(Json.obj(details), "reasoning_tokens", usage, "reasoning_tokens");
  }
  return usage;
 }
 private static void copyTokenCount(Map<String,Object> source, String field, Map<String,Object> target, String name) {
  if (source.get(field) instanceof Number count) target.put(name, count);
 }
 private static long tokenCount(Map<String,Object> usage, String name) {
  return usage.get(name) instanceof Number count ? count.longValue() : 0;
 }
 static void send(HttpExchange x,int code,Object data)throws java.io.IOException{byte[] b=Json.write(data).getBytes(StandardCharsets.UTF_8);x.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");x.getResponseHeaders().set("Cache-Control","no-store");x.sendResponseHeaders(code,b.length);x.getResponseBody().write(b);}
 static void error(HttpExchange x,int status,String msg)throws java.io.IOException{send(x,status,Map.of("error",Map.of("message",msg,"type","gateway_error")));}
 static boolean authorized(HttpExchange x){String a=x.getRequestHeaders().getFirst("Authorization");return a!=null&&MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),("Bearer "+secret).getBytes(StandardCharsets.UTF_8));}
 static void handle(HttpExchange x)throws java.io.IOException{try{String path=x.getRequestURI().getPath(),method=x.getRequestMethod();if(path.equals("/health")&&method.equals("GET")){send(x,200,Map.of("status","up","mock",mock));return;}if (method.equals("GET")) {
   switch (path) {
    case "/" -> {
     Comparison.serve(x, mock || playgroundOnly ? "index.html" : "gateway.html", "text/html; charset=utf-8");
     return;
    }
    case "/playground.css" -> { Comparison.serve(x, "playground.css", "text/css; charset=utf-8"); return; }
    case "/playground.js" -> { Comparison.serve(x, "playground.js", "text/javascript; charset=utf-8"); return; }
    case "/gateway" -> {
     if (!playgroundOnly) { Comparison.serve(x, "gateway.html", "text/html; charset=utf-8"); return; }
    }
   }
  }
  if ((mock || playgroundOnly) && path.equals("/api/compare") && method.equals("POST")) {
   Comparison.compare(x);
   return;
  }
  if ((mock || playgroundOnly) && path.equals("/api/unified/keys") && method.equals("POST")) {
   UnifiedKeys.issue(x);
   return;
  }
  if ((mock || playgroundOnly) && path.startsWith("/api/unified/v1/")) {
   Map<String,Route> keyRoutes = UnifiedKeys.authenticate(x);
   if (keyRoutes == null) { error(x, 401, "Invalid or expired unified key"); return; }
   serveApi(x, path.substring("/api/unified".length()), method, keyRoutes, true);
   return;
  }
  if (playgroundOnly) { error(x, 404, "Unknown endpoint"); return; }
  if(!authorized(x)){error(x,401,"Gateway bearer key required");return;}
  serveApi(x, path, method, routes, false);
 }catch(IllegalArgumentException|ClassCastException|ArithmeticException e){error(x,400,"Invalid request or unsupported model/parameter");}finally{x.close();}}
 static void serveApi(HttpExchange x,String path,String method,Map<String,Route> availableRoutes,boolean unified)throws java.io.IOException{
  if(path.equals("/v1/models")&&method.equals("GET")){send(x,200,Map.of("object","list","data",availableRoutes.values().stream().map(r->Map.of("id",r.alias,"object","model","owned_by",r.provider)).toList()));return;}
  if(!unified&&path.equals("/metrics")&&method.equals("GET")){send(x,200,Map.of("requests",requests.get(),"success",success.get(),"fallbacks",fallbacks.get(),"failures",failures.get()));return;}
  if(!path.equals("/v1/chat/completions")||!method.equals("POST")){error(x,404,"Unknown endpoint");return;}
  if(!budget()){error(x,429,"Rate limit exceeded");return;}if(!slots.tryAcquire()){error(x,429,"Concurrent request limit exceeded");return;}try{byte[] raw=x.getRequestBody().readNBytes(65537);if(raw.length>65536){error(x,413,"Request too large");return;}Map<String,Object> body=Json.obj(Json.parse(new String(raw,StandardCharsets.UTF_8)));if(!Set.of("model","messages","max_tokens","stream","fallback_models").containsAll(body.keySet())||Boolean.TRUE.equals(body.get("stream")))throw new IllegalArgumentException();String model=Json.str(body.get("model"));List<Object> msgs=Json.arr(body.get("messages"));if(msgs.isEmpty()||msgs.size()>30)throw new IllegalArgumentException();for(Object o:msgs){Map<String,Object> m=Json.obj(o);if(!m.keySet().equals(Set.of("role","content"))||!Set.of("system","user","assistant").contains(Json.str(m.get("role")))||Json.str(m.get("content")).length()>16000)throw new IllegalArgumentException();}if(!Json.obj(msgs.get(msgs.size()-1)).get("role").equals("user"))throw new IllegalArgumentException();int max=body.containsKey("max_tokens")?((java.math.BigDecimal)body.get("max_tokens")).intValueExact():512;if(max<1||max>2048)throw new IllegalArgumentException();LinkedHashSet<String> candidates=new LinkedHashSet<>();candidates.add(model);if(body.containsKey("fallback_models")){List<Object> list=Json.arr(body.get("fallback_models"));if(list.size()>2)throw new IllegalArgumentException();list.forEach(o->candidates.add(Json.str(o)));}if(!availableRoutes.keySet().containsAll(candidates))throw new IllegalArgumentException();requests.incrementAndGet();int attempt=0;for(String alias:candidates){if(attempt++>0)fallbacks.incrementAndGet();try{Reply r=call(availableRoutes.get(alias),msgs,max,unified);success.incrementAndGet();send(x,200,completion(availableRoutes.get(alias),r,model,attempt,unified));return;}catch(Failure e){if(e.status!=429&&e.status<500){failures.incrementAndGet();error(x,502,"Provider rejected request; check configuration");return;}}}failures.incrementAndGet();error(x,503,"All eligible providers unavailable");}finally{slots.release();}
 }
 static Map<String,Object> completion(Route route,Reply reply,String requested,int attempts,boolean unified) {
  Map<String,Object> data = new LinkedHashMap<>(Map.of("id","chatcmpl-"+UUID.randomUUID(),"object","chat.completion","created",System.currentTimeMillis()/1000,"model",route.alias,"choices",List.of(Map.of("index",0,"message",Map.of("role","assistant","content",reply.text),"finish_reason","stop")),"usage",reply.usage,"gateway",Map.of("requested_model",requested,"attempts",attempts,"mock",mock)));
  if (unified) data.put("model_details",ModelCatalog.details(route,reply.usage));
  return data;
 }
 public static void main(String[] args)throws Exception{secret=env("GATEWAY_KEY","");playgroundOnly=Boolean.parseBoolean(env("PLAYGROUND_ONLY","false"));if(!playgroundOnly&&secret.length()<16)throw new IllegalArgumentException("Set GATEWAY_KEY (at least 16 characters)");mock=Boolean.parseBoolean(env("MOCK_MODE","true"));if(!playgroundOnly){mainRoutes();if(routes.isEmpty())throw new IllegalArgumentException("No providers configured");}HttpServer server=HttpServer.create(new InetSocketAddress(env("BIND_HOST","127.0.0.1"),Integer.parseInt(env("PORT","8080"))),32);server.createContext("/",Gateway::handle);server.setExecutor(Executors.newFixedThreadPool(12));server.start();if(playgroundOnly&&!mock)ModelCatalog.refresh();System.out.println("Gateway started; mock="+mock+", providers="+routes.size());}
}
