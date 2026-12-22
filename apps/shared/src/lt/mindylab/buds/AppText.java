package lt.mindylab.buds;

/** Only presentation strings use this switch. Desktop callers retain Lithuanian. */
public final class AppText {
    private AppText(){}
    private static volatile boolean lt=true;
    public static void androidLanguage(String preference){lt="lt".equals(preference);}
    public static boolean lithuanian(){return lt;}
    public static String t(String english,String lithuanian){return lt?lithuanian:english;}
}
