package com.nuvio.tv.data.trailer

internal object OfficialTrailerEmbed {
    fun origin(packageName: String): String? =
        packageName.takeIf { it.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) }?.let { "https://$it" }

    fun visible(width: Int, height: Int, visibleWidth: Int, visibleHeight: Int, minimum: Int): Boolean =
        width >= minimum && height >= minimum && visibleWidth >= minimum && visibleHeight >= minimum &&
            visibleWidth.toLong() * visibleHeight > width.toLong() * height / 2

    fun document(videoId: String, packageName: String, muted: Boolean): String? {
        if (!videoId.matches(Regex("[A-Za-z0-9_-]{11}"))) return null
        val origin = origin(packageName) ?: return null
        val mute = if (muted) "event.target.mute();" else ""
        return """
            <!doctype html><html><head>
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <meta name="referrer" content="strict-origin-when-cross-origin">
            <style>html,body,#player{margin:0;width:100%;height:100%;background:black;overflow:hidden}</style>
            </head><body><div id="player"></div><script>
            window.dpState = 'waiting';
            function onYouTubeIframeAPIReady() {
              new YT.Player('player', {
                width:'100%', height:'100%', videoId:'$videoId',
                playerVars:{autoplay:1,playsinline:1,controls:1,rel:0,hl:'pt-BR',enablejsapi:1,origin:'$origin'},
                events:{
                  onReady:function(event){$mute event.target.playVideo();},
                  onStateChange:function(event){
                    if (event.data === 1) window.dpState = 'playing';
                    if (event.data === 0) window.dpState = 'ended';
                  },
                  onError:function(){window.dpState = 'error';},
                  onAutoplayBlocked:function(){window.dpState = 'blocked';}
                }
              });
            }
            </script><script src="https://www.youtube.com/iframe_api"></script></body></html>
        """.trimIndent()
    }
}
