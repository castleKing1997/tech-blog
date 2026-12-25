// 只为看字节码：一行 new 编译出来是哪几条指令。
// javac -encoding UTF-8 NewTrace.java && javap -c NewTrace
public class NewTrace {

    static class Point {
        int x = 7;
        int y;
        Point() { y = 9; }
    }

    public static void main(String[] args) {
        Point p = new Point();
        System.out.println(p.x + p.y);
    }
}
