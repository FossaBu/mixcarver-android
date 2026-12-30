# Starts yt-dlp, which is unpacked next to this file so that Python can keep its compiled form.
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.argv[0] = 'yt-dlp'
if '--js-runtimes' in sys.argv:
    try:
        # YouTube's player script takes a phone many seconds to work through. yt-dlp can keep the result, but doesn't
        # by default because old ones pile up. Mixcarver deletes those itself (Tools.sweep).
        from yt_dlp.extractor.youtube.jsc._builtin.ejs import EJSBaseJCP
        EJSBaseJCP._ENABLE_PREPROCESSED_PLAYER_CACHE = True
    except Exception:
        pass
import yt_dlp

yt_dlp.main()
