package kr.frame.family;

import org.junit.Test;
import static org.junit.Assert.*;

public class AlbumEndpointTest {
    @Test public void privateLinkKeepsAddressAndPortWhileUsingCertificateName() throws Exception {
        String link="https://192.168.10.20:5443/mo/sharing/demo";
        Album album=new Album(link,"","Album.Example.Org");
        assertEquals(link,album.link);
        assertEquals("album.example.org",album.api.getHost());
        assertEquals(5443,album.api.getPort());
        assertEquals("album.example.org",album.modernThumbnail.getHost());
        assertEquals("/mo/sharing/webapi/entry.cgi",album.api.getPath());
    }
    @Test public void domainLinksStillWorkWithoutLocalOverride() throws Exception {
        Album album=new Album("https://photos.example.org/mo/sharing/demo","","");
        assertEquals("photos.example.org",album.api.getHost());
    }
    @Test public void localModeRejectsPublicAndMalformedIpAndInvalidNames() {
        for (String host : new String[]{"8.8.8.8","127.0.0.1","192.168.00.1","example.org","169.254.0.1"}) {
            assertThrows(Album.Problem.class,() -> new Album("https://"+host+"/mo/sharing/demo","","example.org"));
        }
        for (String name : new String[]{"*.example.org","https://example.org","example.org:443","other.example/path","192.168.1.1"}) {
            assertThrows(Album.Problem.class,() -> new Album("https://10.1.2.3/mo/sharing/x","",name));
        }
    }
}
