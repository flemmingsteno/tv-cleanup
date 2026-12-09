package local.tv.hjem;

/** The remote's settings button: Hjem's "Indstillinger" panel on top of whatever is playing (replaces Sony's quick settings). */
public class PanelActivity extends HomeActivity {
    @Override boolean panelOnly() { return true; }
}
