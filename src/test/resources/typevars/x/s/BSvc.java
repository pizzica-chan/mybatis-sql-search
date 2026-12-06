package x.s;
import x.m.BMapper;
public class BSvc implements Svc { private BMapper bMapper; public Object run() { return bMapper.all(); } }
