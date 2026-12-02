package kr.frame.family;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;
import javax.net.ssl.SSLException;

/** Read-only client for the album scope granted by a Synology Photos share link. */
final class Album {
    static final class Problem extends IOException {
        final String kind;
        Problem(String kind, String detail) { super(detail); this.kind = kind; }
    }
    interface Progress { void counted(int count); boolean cancelled(); }
    private static final Pattern SHARE = Pattern.compile("^((?:/[^?#]*)?/)?([A-Za-z]{2})/sharing/([A-Za-z0-9_-]+)/?$");
    private static final int PAGE = 250;
    final String link;
    final String password;
    final String token;
    final URI api;
    final URI modernThumbnail;
    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER);

    Album(String source, String password) throws Problem {
        URI u;
        try { u = new URI(source.trim()); } catch (Exception e) { throw badLink(); }
        if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost() == null || u.getUserInfo() != null
                || Arrays.asList(u.getRawPath().split("/")).contains("..") || !u.normalize().getRawPath().equals(u.getRawPath())) throw badLink();
        Matcher m = SHARE.matcher(u.getRawPath());
        if (!m.matches()) throw badLink();
        String prefix = m.group(1) == null ? "/" : m.group(1);
        if (prefix.startsWith("//") || prefix.contains("%") || prefix.contains("\\")) throw badLink();
        String origin = "https://" + u.getRawAuthority();
        String base = origin + prefix;
        String share = base + m.group(2) + "/sharing/";
        this.token = m.group(3);
        this.link = share + token;
        this.password = password;
        this.api = URI.create(share + "webapi/entry.cgi");
        this.modernThumbnail = URI.create(base + "synofoto/api/v2/p/Thumbnail/get");
    }

    private static Problem badLink() {
        return new Problem("link", "태블릿 브라우저에서 공유 앨범을 연 뒤 /mo/sharing/…가 들어간 전체 HTTPS 주소를 복사해 주세요.");
    }
    static String form(String... pairs) throws IOException {
        StringBuilder b = new StringBuilder();
        for (int i=0; i<pairs.length; i+=2) {
            if (i != 0) b.append('&');
            b.append(URLEncoder.encode(pairs[i],"UTF-8")).append('=').append(URLEncoder.encode(pairs[i+1],"UTF-8"));
        }
        return b.toString();
    }
    static byte[] read(InputStream source, int cap) throws IOException {
        try (InputStream in=source; ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buf=new byte[16384]; int n;
            while ((n=in.read(buf)) != -1) {
                if (out.size() + n > cap) throw new Problem("size","사진 또는 목록 응답이 너무 큽니다.");
                out.write(buf,0,n);
            }
            return out.toByteArray();
        }
    }
    private byte[] request(URI address, String body, boolean sharingHeader, int limit) throws IOException {
        HttpURLConnection c=(HttpURLConnection)address.toURL().openConnection();
        try {
            c.setConnectTimeout(8000); c.setReadTimeout(14000);
            c.setInstanceFollowRedirects(false); c.setUseCaches(false);
            c.setRequestProperty("Accept-Encoding","identity");
            if (sharingHeader) c.setRequestProperty("X-SYNO-SHARING",token);
            synchronized(cookies) {
                for (Map.Entry<String,List<String>> h:cookies.get(address,Collections.<String,List<String>>emptyMap()).entrySet())
                    for (String v:h.getValue()) c.addRequestProperty(h.getKey(),v);
            }
            if (body!=null) {
                c.setRequestMethod("POST"); c.setDoOutput(true);
                c.setRequestProperty("Content-Type","application/x-www-form-urlencoded; charset=UTF-8");
                byte[] b=body.getBytes("UTF-8"); c.setFixedLengthStreamingMode(b.length);
                try (OutputStream o=c.getOutputStream()) {o.write(b);}
            }
            int status=c.getResponseCode();
            synchronized(cookies) {cookies.put(address,c.getHeaderFields());}
            if (status>=300 && status<400) throw new Problem("link","주소가 다른 페이지로 이동합니다. 태블릿 브라우저에서 앨범이 열린 뒤 표시되는 HTTPS 주소를 입력해 주세요.");
            if (status==401 || status==403) throw new Problem("access","앨범 접근이 거절되었습니다. 공유 권한과 앨범 암호를 확인해 주세요.");
            if (status==404 || status==410) throw new Problem("missing","앨범 주소 또는 사진을 찾을 수 없습니다.");
            if (status>=500) throw new Problem("network","시놀로지가 잠시 응답하지 않습니다.");
            if (status!=200) throw new Problem("response","시놀로지 응답을 확인할 수 없습니다 (HTTP "+status+").");
            return read(c.getInputStream(),limit);
        } catch (SSLException e) {
            throw new Problem("network","태블릿에서 신뢰할 수 있는 HTTPS 인증서와 NAS 주소를 확인해 주세요.");
        } finally {c.disconnect();}
    }
    private JSONObject json(String params, boolean share, boolean login) throws IOException {
        byte[] b=request(api,params,share,4*1024*1024);
        JSONObject o;
        try { o=new JSONObject(new String(b,"UTF-8")); } catch(JSONException ex) {
            throw new Problem("link","앨범 대신 웹 페이지가 열렸습니다. QuickConnect를 사용한다면 브라우저에서 앨범이 열린 후의 전체 주소를 입력해 주세요.");
        }
        if (!o.optBoolean("success")) {
            JSONObject err=o.optJSONObject("error"); int n=err==null?-1:err.optInt("code",-1);
            if (login || n==105 || n==106 || n==107 || n==119 || n==120)
                throw new Problem("access","앨범 공유가 켜져 있는지, 암호와 만료일이 맞는지 확인해 주세요 ("+n+").");
            throw new Problem(n==102 || n==103 || n==104?"version":"response","시놀로지가 사진 목록을 제공하지 않았습니다 ("+n+").");
        }
        return o;
    }
    synchronized void login() throws IOException {
        String body=form("api","SYNO.Core.Sharing.Login","version","1","method","login","sharing_id",token);
        if (!password.isEmpty()) body+="&"+form("password",JSONObject.quote(password));
        json(body,false,true);
    }
    JSONArray scan(Progress progress) throws IOException, JSONException {
        login();
        JSONArray rows=new JSONArray(); Set<String> used=new HashSet<String>();
        String version="4"; int offset=0; String priorPage=null;
        for (;;) {
            if (progress.cancelled() || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            String params=form("api","SYNO.Foto.Browse.Item","version",version,"method","list","offset",Integer.toString(offset),
                    "limit",Integer.toString(PAGE),"sort_by","takentime","sort_direction","asc","additional","[\"thumbnail\"]");
            JSONObject response;
            try {response=json(params,true,false);} catch (Problem e) {
                if (offset==0 && version.equals("4") && e.kind.equals("version")) {version="1";continue;}
                throw e;
            }
            JSONObject data=response.optJSONObject("data");
            JSONArray list=data==null?null:data.optJSONArray("list");
            if (list==null) throw new Problem("response","사진 목록 형식을 읽을 수 없습니다.");
            if (list.length()==0) break;
            JSONObject first=list.optJSONObject(0), last=list.optJSONObject(list.length()-1);
            String stamp=(first==null?"":first.optString("id"))+"|"+(last==null?"":last.optString("id"))+"|"+list.length();
            if (stamp.equals(priorPage)) throw new Problem("response","목록을 끝까지 읽지 못했습니다. 잠시 후 다시 시도해 주세요.");
            priorPage=stamp;
            for (int i=0;i<list.length();i++) {
                JSONObject item=list.optJSONObject(i);
                if (item==null || "video".equalsIgnoreCase(item.optString("type")) || "video".equalsIgnoreCase(item.optString("item_type"))) continue;
                JSONObject add=item.optJSONObject("additional");
                JSONObject thumb=add==null?null:add.optJSONObject("thumbnail");
                String id=thumb==null?item.optString("id"):thumb.optString("unit_id",item.optString("id"));
                if (!id.matches("[0-9]+")) id=item.optString("id");
                if (!id.matches("[0-9]+") || !used.add(id)) continue;
                String key=thumb==null?"":thumb.optString("cache_key","");
                if ("null".equals(key)) key="";
                String size="xl";
                if (thumb!=null && !"ready".equalsIgnoreCase(thumb.optString("xl","ready"))) {
                    if ("ready".equalsIgnoreCase(thumb.optString("m"))) size="m";
                    else if ("ready".equalsIgnoreCase(thumb.optString("sm"))) size="sm";
                }
                rows.put(new JSONArray().put(id).put(key).put(size));
            }
            offset+=list.length(); progress.counted(rows.length());
            long total=data.optLong("total",-1);
            if (total>0 && offset>=total) break;
        }
        return rows;
    }
    byte[] thumbnail(String id,String key,String size) throws IOException {
        String q=form("type","unit","id",id,"cache_key",key,"_sharing_id",token,"size",size);
        try {return picture(modernThumbnail+"?"+q);}
        catch (Problem ex) {
            if (!ex.kind.equals("missing") && !ex.kind.equals("image") && !ex.kind.equals("link") && !ex.kind.equals("access")) throw ex;
        }
        return picture(api+"?"+form("api","SYNO.Foto.Thumbnail","method","get","version","2")+"&"+q);
    }
    private byte[] picture(String s) throws IOException {
        byte[] b=request(URI.create(s),null,true,10*1024*1024);
        if(b.length>12 && ((b[0]&255)==255 && (b[1]&255)==216 || (b[0]&255)==137 && b[1]=='P'
                || b[0]=='R' && b[1]=='I' || b[0]=='G' && b[1]=='I')) return b;
        if (b.length<8192 && b.length>0 && b[0]=='{') {
            try {
                JSONObject e=new JSONObject(new String(b,"UTF-8")).optJSONObject("error");
                int n=e==null?-1:e.optInt("code",-1);
                if(n==105||n==106||n==107||n==119||n==120) throw new Problem("access","앨범 연결을 다시 확인해 주세요.");
            } catch(JSONException ignore) {}
        }
        throw new Problem("image","이 사진의 미리보기를 불러올 수 없습니다.");
    }
}
