package p.d;

public class CountSvc {
    private CountMapper countMapper;

    long n() {
        return countMapper.count(c -> c);
    }
}
