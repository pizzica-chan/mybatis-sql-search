package p.conv;

public class Conv {
    private ItemMapper itemMapper;

    String f(Object item) {
        itemMapper.all();
        return itemMapper.toDto(item);
    }
}
