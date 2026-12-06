package e.s;

import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.Path;

@Path("/r")
public class Resource {
    private Core core;

    @GET
    @Path("/{id}")
    public String find(long id) {
        core.touch(id);
        return "";
    }

    @POST
    public void create() {
        core.touch(3);
    }
}
