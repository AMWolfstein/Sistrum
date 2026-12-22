#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <pthread.h>
#include "libavutil/opt.h"
#include "libavutil/channel_layout.h"
#include "libswresample/swresample.h"
static int prec, inr, outr, sox; static enum AVSampleFormat ifmt;
static void *run(void*x){ SwrContext*s=NULL; AVChannelLayout l=AV_CHANNEL_LAYOUT_STEREO;
 swr_alloc_set_opts2(&s,&l,AV_SAMPLE_FMT_FLT,outr,&l,ifmt,inr,0,NULL);
 if(sox){av_opt_set(s,"resampler","soxr",0); av_opt_set_int(s,"precision",prec,0);} int r=swr_init(s); if(r<0){printf("init %d\n",r);return NULL;}
 int B=1024; uint8_t*in=calloc(B*2,8); float*out=malloc(sizeof(float)*2*B*8); const uint8_t*ip[2]={in,in+B*4}; uint8_t*op[1]={(uint8_t*)out}; long tot=0;
 for(int i=0;i<400;i++){ int n=swr_convert(s,op,B*8,ip,B); if(n<0){printf("conv %d\n",n);break;} tot+=n;} 
 int n; while((n=swr_convert(s,op,B*8,NULL,0))>0) tot+=n; swr_free(&s); return (void*)tot;}
int main(int c,char**v){ setvbuf(stdout,NULL,_IONBF,0); sox=atoi(v[1]);prec=atoi(v[2]);inr=atoi(v[3]);outr=atoi(v[4]);int T=atoi(v[5]);int R=atoi(v[6]); ifmt=c>7&&!strcmp(v[7],"s16")?AV_SAMPLE_FMT_S16:AV_SAMPLE_FMT_FLT;
 for(int k=0;k<R;k++){ pthread_t t[32]; void*o=0; for(int i=0;i<T;i++)pthread_create(&t[i],0,run,0); for(int i=0;i<T;i++)pthread_join(t[i],&o); if(k==R-1)printf("ok frames=%ld expect=%.0f\n",(long)o,400.0*1024*outr/inr);} return 0;}
