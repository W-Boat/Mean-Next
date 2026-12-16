# Studio is constructed by the AndroidViewModel factory, not a direct call site.
-keepclassmembers class io.github.wboat.mean.next.ui.Studio {
    public <init>(android.app.Application);
}
