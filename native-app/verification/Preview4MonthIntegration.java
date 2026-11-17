package xyz.haoduoyu.personal.modules;

import java.net.URI;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.ApiClient;

/** Synthetic local Worker contract only; no Android transport, cookies or device data. */
public final class Preview4MonthIntegration {
    public static void main(String[] args) throws Exception {
        if(args.length!=1)throw new IllegalArgumentException("One local test bridge required");
        URI base=URI.create(args[0]);
        check("http".equals(base.getScheme())&&"127.0.0.1".equals(base.getHost())&&base.getPort()>0,"Local bridge only");
        HttpClient http=HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5))
                .proxy(new ProxySelector(){public List<Proxy> select(URI uri){return Collections.singletonList(Proxy.NO_PROXY);}public void connectFailed(URI uri,SocketAddress address,java.io.IOException failure){}}).build();
        final int[] requests={0};
        ApiClient client=new ApiClient((method,path,body)->{
            check("GET".equals(method)&&body==null,"Read only");
            check(path.equals("/api/v1/auth/me")||path.matches("/api/v1/todos\\?date=2026-11-[0-9]{2}"),"Reviewed routes only");
            HttpResponse<String> response=http.send(HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(10)).header("Accept","application/json").GET().build(),HttpResponse.BodyHandlers.ofString());
            requests[0]++;return new ApiClient.Response(response.statusCode(),new JSONObject(response.body()));
        });
        check(ApiClient.isPublicBusiness(client.me()),"Real synthetic public identity must be verified");
        ModuleApi api=new ModuleApi(){public JSONObject object(String path)throws Exception{return client.object("GET",path,null);}public JSONArray array(String path){throw new AssertionError("No collection shortcut");}};
        ModuleData result=TodoMonthReader.read(api,"2026-11");
        JSONObject verified=TodoMonthReader.validate(result.payload,"2026-11");
        check(result.complete&&verified.getBoolean("complete"),"Complete month required");
        JSONArray days=verified.getJSONArray("days");check(days.length()==30,"All 30 days, including empty dates, must be verified");
        int total=0,completed=0,empty=0;boolean original=false;
        for(int i=0;i<days.length();i++){
            JSONObject day=days.getJSONObject(i);JSONArray rows=day.getJSONArray("items");
            if(rows.length()==0)empty++;
            for(int n=0;n<rows.length();n++){
                JSONObject row=rows.getJSONObject(n);total++;if(row.getBoolean("completed"))completed++;
                if("2026-11-03".equals(day.getString("date"))&&"Synthetic month body 😀".equals(row.getString("text")))original=true;
            }
        }
        check(total==3&&completed==1&&empty==28&&original,"Actual Worker row contents and totals must match the isolated fixture");
        check(requests[0]==31,"One identity read plus exactly one GET for each date");
        System.out.println(new JSONObject().put("status","passed").put("days",30).put("rows",total).put("completed",completed).put("empty_days",empty).put("requests",requests[0]).put("business_writes",0));
    }
    private static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
}
