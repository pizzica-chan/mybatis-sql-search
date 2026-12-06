package x.s;
import x.m.AMapper;
public class ASvc implements Svc { private AMapper aMapper; public Object run() { return aMapper.all(); } }
