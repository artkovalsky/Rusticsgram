# ReactionProbe matches a local fixture to the outstanding request with reflection.
-keepclassmembers class io.rustics.gram.EmojiThumb {
    static java.util.LinkedHashMap requests;
}
-keepclassmembers class io.rustics.gram.EmojiThumb$Request {
    long token;
}
