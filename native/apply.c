// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
#define _POSIX_C_SOURCE 200809L
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>

static int word(FILE *f,uint32_t *value) {
    unsigned char b[4]; if(fread(b,1,4,f)!=4)return -1;
    *value=(uint32_t)b[0]|((uint32_t)b[1]<<8)|((uint32_t)b[2]<<16)|((uint32_t)b[3]<<24); return 0;
}
int main(int argc,char **argv) {
    if(argc!=4) { fputs("usage: apply delta input output\n",stderr); return 1; }
    FILE *patch=fopen(argv[1],"rb"), *input=fopen(argv[2],"rb");
    unsigned char *image=0, magic[8]; uint32_t before,after,count,end=0;
    int out=-1,created=0,result=1; struct stat st;
    if(!patch || !input || fstat(fileno(input),&st) || !S_ISREG(st.st_mode))goto done;
    if(fread(magic,1,8,patch)!=8 || memcmp(magic,"EHRD0001",8) || word(patch,&before) || word(patch,&after) || word(patch,&count))goto done;
    if(before<52 || before>8*1024*1024 || after<before || after>8*1024*1024 || st.st_size!=before || count>1024)goto done;
    image=calloc(1,after); if(!image || fread(image,1,before,input)!=before)goto done;
    for(uint32_t i=0;i<count;i++) {
        uint32_t offset,size;
        if(word(patch,&offset) || word(patch,&size) || !size || offset<end || offset>after || size>after-offset)goto done;
        if(fread(image+offset,1,size,patch)!=size)goto done;
        end=offset+size;
    }
    if(fgetc(patch)!=EOF || ferror(patch))goto done;
    out=open(argv[3],O_WRONLY|O_CREAT|O_EXCL,0644); if(out<0)goto done; created=1;
    for(size_t at=0;at<after;) {
        ssize_t written=write(out,image+at,after-at);
        if(written<0 && errno==EINTR)continue;
        if(written<=0)goto done;
        at+=(size_t)written;
    }
    if(fsync(out))goto done;
    if(close(out)) { out=-1; goto done; } out=-1; result=0;
done:
    if(out>=0)close(out);
    if(result && created)unlink(argv[3]);
    if(patch)fclose(patch); if(input)fclose(input); free(image);
    if(result)fputs("HomeRoute: invalid input, delta, or output; original left unchanged\n",stderr);
    return result;
}
