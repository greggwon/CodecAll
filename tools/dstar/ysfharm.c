/* stdin: 7-byte hr frames -> per frame: r f0 L G v1..v8 lm1..lmL (log2 amp) */
#include "../../../../../../../Users/gregg/Documents/vocals/src/ambe2hr.c"
#include <stdio.h>
int main(void){ unsigned char by[7]; uint8_t b[49]; voc_hr_state s; voc_params p; int i,l,k; voc_hr_init(&s);
 while(fread(by,1,7,stdin)==7){
  for(i=0;i<49;i++) b[i]=(by[i>>3]>>(7-(i&7)))&1;
  int r=voc_hr_decode(&s,b,&p); float f0=p.w0*8000/(2*M_PI);
  int vb[8]={0},nb[8]={0};
  for(l=1;l<=p.L;l++){ int k8=(int)(l*f0/500); if(k8>7)k8=7; vb[k8]+=p.voiced[l]; nb[k8]++; }
  printf("%d %.3f %d %.4f",r,f0,p.L,s.g_prev);
  for(k=0;k<8;k++) printf(" %d",nb[k]?(2*vb[k]>=nb[k]):0);
  for(l=1;l<=p.L;l++) printf(" %.3f",log2f(p.amp[l]+1e-3f));
  printf("\n"); } return 0; }
