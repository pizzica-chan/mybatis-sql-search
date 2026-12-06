package x.s;
public abstract class BaseLocal<S extends Svc> {
  protected S svc;
  public Object go() { S s = svc; return s.run(); }
  public Object viaThis() { return this.svc.run(); }
}
