package p.conv;

// MapStruct の mapper。MyBatis の p.m.ItemMapper と同じ単純名で、同じパッケージの Conv から import せずに使う
@org.mapstruct.Mapper
public interface ItemMapper {
    String toDto(Object item);

    String all();
}
