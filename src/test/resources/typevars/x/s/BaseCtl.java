package x.s;
public abstract class BaseCtl<S extends Svc> { protected S service; public Object handle() { return service.run(); } }
